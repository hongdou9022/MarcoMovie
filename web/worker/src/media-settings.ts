import type { Hono } from "hono";
import { admin, fail, json, one, revision, type AppEnv, type C } from "./common";
import { managedDeviceOwner, browserOwner, deviceTag, openPrivate, readPrivate, writePrivate } from "./private-settings";

type Mode = "enabled" | "disabled";
type Provider = { mode: Mode; apiKey: string };
type Tmdb = Provider & { apiProxy: string; imageProxy: string; language: string };
type MediaSettings = {
  tmdb: Tmdb;
  mdblist: Provider;
  ratings: { managed: boolean; douban: boolean; tmdb: boolean; mdblist: boolean; rotten: boolean };
};
const initial = (): MediaSettings => ({
  tmdb:{ mode:"disabled", apiKey:"", apiProxy:"", imageProxy:"", language:"zh-CN" },
  mdblist:{ mode:"disabled", apiKey:"" },
  ratings:{ managed:true, douban:true, tmdb:true, mdblist:true, rotten:true }
});
async function profile(c:C,user:string,row:Awaited<ReturnType<typeof readPrivate>>) {
  const p = await openPrivate(c,"metadata",user,row,initial);
  // Older records may have opted into local keys. Never activate a saved, disabled key.
  for (const provider of [p.tmdb,p.mdblist]) {
    if (provider.mode !== "enabled" || !provider.apiKey) provider.mode = "disabled";
  }
  p.ratings.managed = true;
  return p;
}

function allowed(o:any, fields:string[]) {
  if (!o || typeof o!=="object" || Array.isArray(o) || Object.keys(o).some(k=>!fields.includes(k)))
    fail(400,"invalid_metadata");
}
function proxy(v:unknown) {
  if (v==="") return "";
  if (typeof v!=="string" || v.length>1024 || !/^https:\/\/[^/]/.test(v) ||
      /[\s\x00-\x1f\x7f\\?#@|^]|%(?![a-f\d]{2})/i.test(v)) return fail(400,"invalid_metadata_proxy");
  try {
    const u = new URL(v);
    // A URL that java.net.URI cannot parse as a server address invalidates
    // the entire profile, including the unrelated MDBList credential.
    const host=u.hostname.replace(/\.$/,""), normalized=u.href.replace(/\/+$/,"");
    if (!host || u.username || u.password || u.port==="0" || normalized.length>1024 ||
        /[\[\]]/.test(u.pathname)) throw Error();
    // URL canonicalizes IPv4, bracketed IPv6 and international domain names.
    if (!host.startsWith("[") && !/^\d+\.\d+\.\d+\.\d+$/.test(host)) {
      const labels=host.split(".");
      if (host.length>253 || (labels.length>1 && !/^[a-z]/.test(labels[labels.length-1])) ||
          labels.some(label=>!/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(label))) throw Error();
    }
    return normalized;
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
    if (!["enabled","disabled"].includes(part.mode)) fail(400,"invalid_metadata");
    if (part.mode==="disabled" && part.apiKey!==null) fail(400,"invalid_metadata_key");
    const credential=part.apiKey===undefined?previous.apiKey:part.apiKey===null?"":part.apiKey;
    if (typeof credential!=="string" || credential.length>2048 ||
        (credential && !/^[A-Za-z0-9._~-]+$/.test(credential)) ||
        (credential && credential.length<(name==="tmdb"?16:1)) ||
        ((part.mode==="enabled") !== !!credential)) fail(400,"invalid_metadata_key");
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
    if (body.ratings.managed!==true || keys.some(k=>typeof body.ratings[k]!=="boolean")) fail(400,"invalid_metadata");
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
// The original administrator row and its encryption context are the site profile.
// Ignore legacy member rows, including when the administrator has no settings.
async function siteMetadata(c:C) {
  try {
    return await one(c.env,`
      SELECT m.user_id,m.revision,m.ciphertext,m.updated_at
      FROM users u JOIN account_media_settings m ON m.user_id=u.id
      WHERE u.role='admin' AND u.enabled=1`);
  } catch (e) {
    if (String(e).includes("no such table")) return fail(503,"metadata_not_ready");
    throw e;
  }
}

export function mediaSettingsRoutes(app:Hono<AppEnv>) {
  const base="/api/v2/me/media-settings";
  app.get(base,async c=>{
    admin(c);
    const user=browserOwner(c), row=await readPrivate(c,"metadata",user);
    return c.json(describe(await profile(c,user,row),row?.revision??0,row?.updated_at??0));
  });
  app.patch(base,async c=>{
    admin(c);
    const user=browserOwner(c), body=await json(c), current=revision(body.revision);
    const row=await readPrivate(c,"metadata",user);
    if ((row?.revision??0)!==current) fail(409,"conflict");
    const next=update(await profile(c,user,row),body);
    const time=await writePrivate(c,"metadata",user,current,next);
    return c.json(describe(next,current+1,time));
  });
  app.get(base+"/device",async c=>{
    const a=managedDeviceOwner(c);
    const row=await siteMetadata(c), rev=row?.revision??0;
    // Legacy TV clients reject the entire profile if it contains MDBList.
    const tv=a.kind==="android_tv", tvRatings=tv && c.req.header("X-CloudTV-Media")==="2";
    if (tv) c.header("Vary","X-CloudTV-Media",{append:true});
    if (await deviceTag(c,tvRatings?"media-3-tv2":"media-3",rev)) return c.body(null,304);
    const p=row?await profile(c,row.user_id,row):initial();
    return c.json({schemaVersion:1,revision:rev,tmdb:toDevice(p.tmdb),
      ...(tv&&!tvRatings?{}:{mdblist:toDevice(p.mdblist),ratings:p.ratings})});
  });
}
