import { actor, digest, fail, one, sql, type C, type Environ } from "./common";

const stores = {
  metadata: { table:"account_media_settings", key:"METADATA_KEY", label:"media-settings-v1" },
  drive: { table:"account_drive_settings", key:"DRIVE_KEY", label:"drive-settings-v1" },
} as const;
type Scope = keyof typeof stores;
type Row = {revision:number; ciphertext:string; updated_at:number};
const encoder = new TextEncoder();
const unpack = (v:string) => Uint8Array.from(atob(v), c => c.charCodeAt(0));
const pack = (v:Uint8Array) => btoa(Array.from(v, x => String.fromCharCode(x)).join(""));

function requireTransport(c:C) {
  const u = new URL(c.req.url);
  if (u.protocol !== "https:" && !(c.env.STAGE === "local" && ["localhost","127.0.0.1","[::1]"].includes(u.hostname)))
    fail(403,"https_required");
}

export function browserOwner(c:C) {
  requireTransport(c);
  const a = actor(c);
  if (a.device_id || a.kind || c.req.header("Authorization")) fail(403,"web_only");
  return a.id;
}

export function driveBrowserOwner(c:C) {
  const user = browserOwner(c);
  if (actor(c).role !== "vip") fail(403,"vip_required");
  return user;
}

export function managedDeviceOwner(c:C) {
  requireTransport(c);
  const a = actor(c);
  if (a.role !== "vip") fail(403,"vip_required");
  if (!c.req.header("Authorization")?.startsWith("Bearer ") || !a.device_id || !a.kind ||
      !["android_phone","android_pad","android_tv","windows","ios_phone","ios_pad"].includes(a.kind)) fail(403,"wrong_device");
  return a;
}

export async function deviceTag(c:C, schema:string, rev:number) {
  const a = actor(c);
  const tag = '"' + schema + '-' + await digest(JSON.stringify([a.id,a.kind,rev])) + '"';
  c.header("ETag",tag);
  return c.req.header("If-None-Match") === tag;
}

async function key(env:Environ, scope:Scope) {
  const encoded = env[stores[scope].key];
  if (!encoded) return fail(503,scope+"_key_missing");
  try {
    const raw = unpack(encoded);
    if (raw.length !== 32 || (scope === "drive" &&
        (encoded === env.METADATA_KEY || encoded === env.CATALOG_KEY))) throw Error();
    return await crypto.subtle.importKey("raw",raw,"AES-GCM",false,["encrypt","decrypt"]);
  } catch { return fail(503,scope+"_key_invalid"); }
}

// The metadata label must stay byte-compatible with profiles written before drive support.
function params(scope:Scope,user:string,rev:number,iv:Uint8Array) {
  return {name:"AES-GCM",iv,additionalData:encoder.encode(JSON.stringify([stores[scope].label,user,rev]))};
}

export async function readPrivate(c:C,scope:Scope,user:string):Promise<Row|null> {
  try {
    return await one(c.env,"SELECT revision,ciphertext,updated_at FROM "+stores[scope].table+" WHERE user_id=?",user);
  } catch (e) {
    if (String(e).includes("no such table")) return fail(503,scope+"_not_ready");
    throw e;
  }
}

export async function openPrivate<T>(c:C,scope:Scope,user:string,row:Row|null,initial:()=>T):Promise<T> {
  if (!row && actor(c).device_id) return initial();
  const secret = await key(c.env,scope);
  if (!row) return initial();
  try {
    const [nonce,body] = row.ciphertext.split(".");
    const bytes = await crypto.subtle.decrypt(params(scope,user,row.revision,unpack(nonce)),secret,unpack(body));
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch { return fail(503,scope+"_unavailable"); }
}

export async function sealPrivate(c:C,scope:Scope,user:string,next:number,profile:unknown) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const bytes = await crypto.subtle.encrypt(params(scope,user,next,iv),await key(c.env,scope),
    encoder.encode(JSON.stringify(profile)));
  return pack(iv)+"."+pack(new Uint8Array(bytes));
}

export async function writePrivate(c:C,scope:Scope,user:string,current:number,profile:unknown) {
  const table = stores[scope].table, next = current + 1;
  const ciphertext = await sealPrivate(c,scope,user,next,profile), time = Date.now();
  // Compare and swap also covers two concurrent first saves. Keep the revision after a clear.
  const result = current === 0
    ? await sql(c.env,"INSERT INTO "+table+" (user_id,revision,ciphertext,updated_at) VALUES(?,1,?,?) ON CONFLICT(user_id) DO NOTHING",user,ciphertext,time).run()
    : await sql(c.env,"UPDATE "+table+" SET revision=revision+1,ciphertext=?,updated_at=? WHERE user_id=? AND revision=?",ciphertext,time,user,current).run();
  if (result.meta.changes !== 1) fail(409,"conflict");
  return time;
}
