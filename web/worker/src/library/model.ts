import * as v2 from "./identity";
import { Fault } from "../common";
export const limits={favorites:500,history:200,progress:5000,pinnedFavorites:10,sourcesPerMedia:5} as const;
export type Kind="media"|"source"|"alias"|"favorite"|"history"|"progress";
export type Obj=Record<string,any>;
export class LibraryFault extends Fault { constructor(status:number,code:string,readonly details:Obj={}){super(status,code)} }
export function reject(status:number,code:string,details:Obj={}):never {throw new LibraryFault(status,code,details)}
export const uuid=(v:any)=>typeof v==="string"&&/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/.test(v);
export const int=(v:any,lo=0,hi=Number.MAX_SAFE_INTEGER)=>Number.isSafeInteger(v)&&v>=lo&&v<=hi;
export const object=(v:any):v is Obj=>v!==null&&typeof v==="object"&&!Array.isArray(v);
export function keys(v:any,required:string[],optional:string[]=[]){return object(v)&&required.every(k=>Object.hasOwn(v,k))&&Object.keys(v).every(k=>required.includes(k)||optional.includes(k))}
export const stable=(value:any):string=>Array.isArray(value)?"["+value.map(stable).join(",")+"]":object(value)?"{"+Object.keys(value).sort().map(k=>JSON.stringify(k)+":"+stable(value[k])).join(",")+"}":JSON.stringify(value);
export const tuple=(...v:string[])=>JSON.stringify(v);
export const specs:Record<string,string>={
 "media.upsert":"mediaId title year mediaType season externalIds","media.merge":"mediaId targetMediaId targetRevision confirmed",
 "source.bind":"mediaId lineId vodId editionId matchType","source.unbind":"mediaId sourceId","favorite.add":"mediaId","favorite.remove":"mediaId","favorite.pin":"mediaId pinnedRank",
 "history.update":"mediaId editionId episodeId lineId","history.hide":"mediaId","history.remove":"mediaId clearProgress","history.clear":"clearProgress",
 "progress.update":"mediaId editionId episodeId positionMs durationMs playSessionId sessionSeq intent","progress.complete":"mediaId editionId episodeId positionMs durationMs playSessionId sessionSeq","progress.restart":"mediaId editionId episodeId positionMs durationMs playSessionId sessionSeq","progress.clear":"scope"
};
const slug=(v:any)=>typeof v==="string"&&/^[a-zA-Z0-9._-]{1,64}$/.test(v);
const label=(v:any,n:number)=>typeof v==="string"&&v.trim()===v&&v.length>0&&new TextEncoder().encode(v).length<=n&&!/[\x00-\x1f\x7f\\/?#&=:@|]/.test(v);
export function validate(b:any){
 if(!keys(b,["schemaVersion","cursor","operations"],["batchId","deviceSeq","page","limit"]))reject(400,"invalid_request");
 if(b.schemaVersion!==1&&b.schemaVersion!==2)reject(400,"unsupported_schema");
 if(!int(b.cursor)||!Array.isArray(b.operations)||b.operations.length>8||("limit" in b&&!int(b.limit,1,100)))reject(400,"invalid_request");
 if(b.operations.length?(!uuid(b.batchId)||!int(b.deviceSeq,1)||"page" in b):("batchId" in b||"deviceSeq" in b||("page" in b&&typeof b.page!=="string")))reject(400,"invalid_request");
 const targets=new Set<string>();
 for(const [i,o] of b.operations.entries()){
  const bad=():never=>reject(400,"invalid_operation",{opIndex:i});
  const types=b.schemaVersion===2?{...specs,...v2.operations}:specs;
  if(!object(o)||!Object.hasOwn(types,o.type))bad();
  const req=types[o.type].split(" ");if(o.type==="progress.clear"){if(!["episode","media","all"].includes(o.scope))bad();if(o.scope!=="all")req.push("mediaId");if(o.scope==="episode")req.push("editionId","episodeId")}
  if(!keys(o,["type","baseRevision",...req],["observedRevision",...(b.schemaVersion===2?v2.options[o.type]??[]:[])])||!int(o.baseRevision)||!int(o.observedRevision??b.cursor,o.baseRevision,b.cursor)||o.observedRevision===null)bad();
  if(b.schemaVersion===2&&!v2.valid(o,i,b))bad();
  for(const k of ["mediaId","targetMediaId","playSessionId","sourceId"])if(k in o&&!uuid(o[k]))bad();
  if("mediaType" in o&&(!["movie","series","variety","other"].includes(o.mediaType)||typeof o.title!=="string"||!o.title.trim()||Array.from(o.title.trim()).length>160||/[\x00-\x1f\x7f]/.test(o.title)||(o.year!==null&&!int(o.year,1800,2200))||(o.season!==null&&!int(o.season,0,999))||!keys(o.externalIds,[],["imdb","tmdb","douban"])||Object.values(o.externalIds).some(v=>typeof v!=="string"||!/^[a-zA-Z0-9-]{1,40}$/.test(v))))bad();
  if("confirmed" in o&&(o.confirmed!==true||o.mediaId===o.targetMediaId||!int(o.targetRevision,0,o.observedRevision??b.cursor)))bad();
  for(const k of ["editionId","episodeId"])if(k in o&&!slug(o[k]))bad();
  if("lineId" in o&&!(o.lineId===null&&o.type==="history.update")&&!label(o.lineId,128))bad();
  if("vodId" in o&&!label(o.vodId,256))bad();
  if("matchType" in o&&!["confirmed","verified"].includes(o.matchType))bad();
  if("pinnedRank" in o&&o.pinnedRank!==null&&!int(o.pinnedRank,1,10))bad();
  if("clearProgress" in o&&typeof o.clearProgress!=="boolean")bad();
  if("sessionSeq" in o&&(!int(o.sessionSeq,1)||!int(o.positionMs,0,604800000)||(o.durationMs!==null&&(!int(o.durationMs,1,604800000)||o.positionMs>o.durationMs))))bad();
  if("intent" in o&&!["seek","tick","takeover"].includes(o.intent))bad();
  if((["media.merge","history.clear","progress.clear"].includes(o.type)||o.type==="history.remove"&&o.clearProgress)&&b.operations.length!==1)bad();
  const target=tuple(o.type.split(".")[0],o.mediaId??"",o.type.startsWith("source.")?o.sourceId??v2.natural(o.lineId,o.vodId,o.editionId,o.scope):o.type.startsWith("progress.")?tuple(o.editionId??"",o.episodeId??""):"");
  if(targets.has(target))bad();targets.add(target);
 }
}
export type State={schema_version?:number,identity_bytes?:number,revision:number,min_revision:number,favorites:number,pinned:number,history:number,progress:number,history_clear:number,progress_clear:number};
export const empty:State={revision:0,min_revision:0,favorites:0,pinned:0,history:0,progress:0,history_clear:0,progress_clear:0};
export type Row={kind:Kind,key:string,media:string,natural:string,rev:number,at:number,deleted:number,body:Obj|null,writer:string|null,clear_rev:number,seen_seq?:number};
export const unpack=(r:any):Row=>({...r,body:r.body?JSON.parse(r.body):null});
export const counts=(s:State)=>({favorites:s.favorites,pinnedFavorites:s.pinned,history:s.history,progress:s.progress});
