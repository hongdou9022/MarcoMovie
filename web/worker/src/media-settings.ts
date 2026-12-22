import type { Hono } from "hono";
import { actor, fail, json, one, revision, sql, type AppEnv, type C, type Environ } from "./common";

type Mode = "local" | "enabled" | "disabled";
type Provider = { mode: Mode; apiKey: string };
type Tmdb = Provider & { apiProxy: string; imageProxy: string; language: string };
type MediaSettings = {
  tmdb: Tmdb;
  mdblist: Provider;
  ratings: { managed: boolean; douban: boolean; tmdb: boolean; mdblist: boolean; rotten: boolean };
};
const initial = (): MediaSettings => ({
  tmdb:{ mode:"local", apiKey:"", apiProxy:"", imageProxy:"", language:"zh-CN" },
  mdblist:{ mode:"local", apiKey:"" },
  ratings:{ managed:false, douban:true, tmdb:true, mdblist:true, rotten:true }
});
const encoder = new TextEncoder();
const unpack = (v:string) => Uint8Array.from(atob(v), c => c.charCodeAt(0));
const pack = (v:Uint8Array) => btoa(Array.from(v, x => String.fromCharCode(x)).join(""));
async function key(env:Environ) {
  if (!env.METADATA_KEY) return fail(503,"metadata_key_missing");
  try {
    const raw = unpack(env.METADATA_KEY);
    if (raw.length !== 32) throw Error();
    return await crypto.subtle.importKey("raw",raw,"AES-GCM",false,["encrypt","decrypt"]);
  } catch { return fail(503,"metadata_key_invalid"); }
}
// Bind each envelope to the authenticated owner and version. Use a key distinct from feed storage.
function params(user:string, rev:number, iv:Uint8Array) {
  return { name:"AES-GCM", iv, additionalData:encoder.encode(JSON.stringify(["media-settings-v1",user,rev])) };
}
async function seal(env:Environ,user:string,rev:number,profile:MediaSettings) {
  const iv=crypto.getRandomValues(new Uint8Array(12));
  const bytes=await crypto.subtle.encrypt(params(user,rev,iv),await key(env),encoder.encode(JSON.stringify(profile)));
  return pack(iv)+"."+pack(new Uint8Array(bytes));
}
async function open(env:Environ,user:string,row:any):Promise<MediaSettings> {
  if (!row) return initial();
  const secret=await key(env);
  try {
    const [nonce,body]=row.ciphertext.split(".");
    const bytes=await crypto.subtle.decrypt(params(user,row.revision,unpack(nonce)),secret,unpack(body));
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch { return fail(503,"metadata_unavailable"); }
}
function allowed(o:any, fields:string[]) {
  if (!o || typeof o!=="object" || Array.isArray(o) || Object.keys(o).some(k=>!fields.includes(k)))
    fail(400,"invalid_metadata");
}
function proxy(v:unknown) {
  if (v==="") return "";
  if (typeof v!=="string" || v.length>1024 || /[\s\\?#@]/.test(v)) return fail(400,"invalid_metadata_proxy");
  try {
    const u = new URL(v);
    if (!v.startsWith("https://") || !u.host || u.username || u.password || u.port==="0")
      throw Error();
    return u.href.replace(/\/+$/,"");
  } catch { return fail(400,"invalid_metadata_proxy"); }
}
function update(before:MediaSettings, body:any) {
  allowed(body,["revision","tmdb","mdblist","ratings"]);
  if (Object.keys(body).length<2) fail(400,"invalid_metadata");
  const p = initial();
  for (const name of ["tmdb","mdblist"] as const) {
    const part=body[name], previous=before[name];
    if (part===undefined) { Object.assign(p[name],previous); continue; }
    allowed(part,name==="tmdb"?["mode","apiKey","language","apiProxy","imageProxy"]:["mode","apiKey"]);
    if (!["local","enabled","disabled"].includes(part.mode)) fail(400,"invalid_metadata");
    if (part.mode==="local") {
      if (part.apiKey) fail(400,"invalid_metadata");
      continue; // Reset deletes the stored key, not the independent on-device settings.
    }
    const credential=part.apiKey===undefined?previous.apiKey:part.apiKey===null?"":part.apiKey;
    if (typeof credential!=="string" || credential.length>2048 ||
        (credential && !/^[A-Za-z0-9._~-]+$/.test(credential)) ||
        (credential && credential.length<(name==="tmdb"?16:1)) ||
        (part.mode==="enabled" && !credential)) fail(400,"invalid_metadata_key");
    p[name].mode=part.mode;
    p[name].apiKey=credential;
    if (name==="tmdb") {
      const tmdb=p.tmdb;
      tmdb.language=part.language===undefined?before.tmdb.language:part.language;
      if (!["zh-CN","zh-TW","en-US"].includes(tmdb.language)) fail(400,"invalid_metadata");
      tmdb.apiProxy=part.apiProxy===undefined?before.tmdb.apiProxy:proxy(part.apiProxy);
      tmdb.imageProxy=part.imageProxy===undefined?before.tmdb.imageProxy:proxy(part.imageProxy);
      // The proxy receives the TMDB credential. A saved key cannot silently be redirected.
      if (tmdb.apiProxy && tmdb.apiProxy!==before.tmdb.apiProxy && credential && !part.apiKey)
        fail(400,"confirm_metadata_proxy");
    }
  }
  if (body.ratings===undefined) p.ratings=before.ratings;
  else {
    const keys=Object.keys(p.ratings);
    allowed(body.ratings,keys);
    if (keys.some(k=>typeof body.ratings[k]!=="boolean")) fail(400,"invalid_metadata");
    p.ratings=body.ratings;
  }
  return p;
}
function masked(p:Provider) {
  const { apiKey, ...fields }=p;
  return { ...fields, configured:!!apiKey };
}
function describe(profile:MediaSettings,rev:number,updatedAt:number) {
  return {revision:rev,updatedAt,tmdb:masked(profile.tmdb),mdblist:masked(profile.mdblist),ratings:profile.ratings};
}
function toDevice(p:Provider) {
  return p.mode==="enabled"?p:{mode:p.mode};
}
function requireTransport(c:C){
  const u=new URL(c.req.url);
  if (u.protocol!=="https:" && !(c.env.STAGE==="local" && ["localhost","127.0.0.1","[::1]"].includes(u.hostname)))
    fail(403,"https_required");
}
function browser(c:C){
  requireTransport(c);
  const a=actor(c);
  if(a.device_id || a.kind || c.req.header("Authorization")) fail(403,"web_only");
  return a.id;
}
async function read(c:C, user:string) {
  try {
    return await one(c.env,"SELECT revision,ciphertext,updated_at FROM account_media_settings WHERE user_id=?",user);
  } catch (e) {
    if (String(e).includes("no such table")) return fail(503,"metadata_not_ready");
    throw e;
  }
}
export function mediaSettingsRoutes(app:Hono<AppEnv>) {
  const base="/api/v2/me/media-settings";
  app.get(base,async c=>{
    const user=browser(c), row=await read(c,user);
    if (!row) await key(c.env);
    return c.json(describe(await open(c.env,user,row),row?.revision??0,row?.updated_at??0));
  });
  app.patch(base,async c=>{
    const user=browser(c), body=await json(c), current=revision(body.revision);
    const row=await read(c,user);
    if ((row?.revision??0)!==current) fail(409,"conflict");
    const next=update(await open(c.env,user,row),body);
    const ciphertext=await seal(c.env,user,current+1,next), time=Date.now();
    // An atomic compare-and-swap also guards two concurrent first saves.
    const result=current===0
      ? await sql(c.env,"INSERT INTO account_media_settings VALUES(?,1,?,?) ON CONFLICT(user_id) DO NOTHING",user,ciphertext,time).run()
      : await sql(c.env,"UPDATE account_media_settings SET revision=revision+1,ciphertext=?,updated_at=? WHERE user_id=? AND revision=?",ciphertext,time,user,current).run();
    if (result.meta.changes!==1) fail(409,"conflict");
    return c.json(describe(next,current+1,time));
  });
  app.get(base+"/device",async c=>{
    requireTransport(c);
    const a=actor(c);
    if (!c.req.header("Authorization")?.startsWith("Bearer ") || !a.device_id || !a.kind ||
        !["android_phone","android_pad","android_tv"].includes(a.kind)) fail(403,"wrong_device");
    const row=await read(c,a.id), rev=row?.revision??0;
    const tag='"media-1-'+a.kind+'-'+rev+'"';
    c.header("ETag",tag);
    if (c.req.header("If-None-Match")===tag) return c.body(null,304);
    const p=await open(c.env,a.id,row);
    return c.json({schemaVersion:1, revision:rev, tmdb:toDevice(p.tmdb),
      ...(a.kind==="android_tv"?{}:{mdblist:toDevice(p.mdblist),ratings:p.ratings})});
  });
}
