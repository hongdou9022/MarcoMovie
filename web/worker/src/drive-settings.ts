import type { Hono } from "hono";
import { fail, json, revision, type AppEnv, type C } from "./common";
import { privateDeviceOwner, driveBrowserOwner, deviceTag, openPrivate, readPrivate, writePrivate } from "./private-settings";

const drives = ["quark","uc","baidu","ali","115","189","139","123","thunder","pikpak","uc_tv"] as const;
export type Drive = typeof drives[number];
type Credentials = Partial<Record<Drive,string>>;
const empty = ():Credentials => ({});
const invalid = ():never => fail(400,"invalid_drive_credential");

function describe(profile:Credentials,revision:number,updatedAt:number) {
  const status = drives.map(k => [k,{configured:!!profile[k]}]);
  return {revision,updatedAt,drives:Object.fromEntries(status)};
}

function ucTv(value:string) {
  const token = /^[A-Za-z0-9._~+/=%:-]{12,4096}$/;
  if (!value.startsWith("{")) {
    const raw = value.replace(/^(uc_tv_token|uc_token)=/i,"");
    return token.test(raw) && !/^__puu?s=/i.test(raw) ? raw : invalid();
  }
  let p;
  try { p = JSON.parse(value); } catch { return invalid(); }
  const refresh = p.refresh_token ?? p.refreshToken ?? p.uc_token ?? p.uc_tv_token ?? p.tv_refresh_token;
  const access = p.access_token ?? p.accessToken;
  const device = p.device_id ?? p.deviceId;
  const expires = p.expires_at ?? p.expiresAt ?? p.expires_at_ms ?? p.expiresAtMs;
  if (typeof refresh !== "string" || !token.test(refresh) || /^__puu?s=/i.test(refresh)
      || (access != null && (typeof access !== "string" || !token.test(access)))
      || (device != null && (typeof device !== "string" || !/^[!-~]{1,256}$/.test(device)))
      || (expires != null && (!Number.isSafeInteger(expires) || expires<0))) return invalid();
  // Keep only fields understood by both Android implementations.
  return JSON.stringify({refresh_token:refresh,access_token:access??undefined,
    device_id:device??undefined,expires_at:expires??undefined});
}

export function credential(drive:Drive,raw:unknown) {
  if (typeof raw !== "string" || raw.length > 8192 || /[^\x20-\x7e]/.test(raw)) return invalid();
  const value = raw.trim();
  if (value.length < 10 || /^[^\s@:]+@[^\s@:]+[:#|]/.test(value) ||
      /^(?:https?:|\.?\/|undefined$|\[)|<html|<!doctype|404 not found|502 bad gateway|nginx\/|(?:^|[;"\s])(?:pass(?:word|wd)?|pwd)["\s]*[=:]/i.test(value))
    return invalid();
  if (drive === "uc_tv") {
    const normalized = ucTv(value);
    return normalized.length <= 8192 ? normalized : invalid();
  }
  if (drive === "ali") {
    const token = value.replace(/^(?:ali_token|refresh_token)=/i,"");
    if (!/^[A-Za-z0-9._~+/=%:-]{16,1024}$/.test(token) ||
        (token.length > 160 && !/^eyJ[\w-]{7,}\.[\w-]{10,}\.[\w-]{10,}$/.test(token))) return invalid();
    return token;
  }
  if (value.startsWith("{")) {
    if (drive !== "189" && drive !== "123") return invalid();
    let fields;
    try { fields = JSON.parse(value); } catch { return invalid(); }
    if (!Object.entries(fields).some(([key,v]) => /token|cookie|authorization/i.test(key)
        && typeof v === "string" && v.length >= 8) ||
        Object.entries(fields).some(([key,v]) => /passw|pwd/i.test(key) ||
          (typeof v !== "string" && typeof v !== "number") || /[^\x20-\x7e]/.test(String(v)))) return invalid();
    const normalized = JSON.stringify(fields);
    return normalized.length <= 8192 ? normalized : invalid();
  }
  const cookie = value.replace(/^cookie:\s*/i,"").trim();
  if (drive === "quark" || drive === "uc" || drive === "baidu") {
    const matches = drive === "baidu" ? /(?:^|;\s*)BDUSS=[^;\s]{12,}/i : /(?:^|;\s*)__puu?s=[^;\s]+/i;
    if (!matches.test(cookie) || cookie.length < 10) return invalid();
  }
  return cookie.length >= 10 && !/^(?:https?:|\.?\/|<|\[|\{)/i.test(cookie) ? cookie : invalid();
}

function update(current:Credentials,body:Record<string,unknown>) {
  const changes = body.drives;
  if (Object.keys(body).some(k=>k!=="revision" && k!=="drives") ||
      !changes || typeof changes !== "object" || Array.isArray(changes) ||
      !Object.keys(changes).length) fail(400,"invalid_drive_settings");
  const next = {...current};
  for (const [name,raw] of Object.entries(changes)) {
    const drive = drives.find(k => k === name);
    if (!drive) return fail(400,"invalid_drive_settings");
    if (raw === null) delete next[drive];
    else next[drive] = credential(drive,raw);
  }
  return next;
}

export async function saveDrives(c:C,user:string,body:Record<string,unknown>) {
  const current=revision(body.revision), row=await readPrivate(c,"drive",user);
  if ((row?.revision??0)!==current) fail(409,"conflict");
  const next=update(await openPrivate(c,"drive",user,row,empty),body);
  const time=await writePrivate(c,"drive",user,current,next);
  return c.json(describe(next,current+1,time));
}

export function driveSettingsRoutes(app:Hono<AppEnv>) {
  const base="/api/v2/me/drive-settings";
  app.get(base,async c=>{
    const user=driveBrowserOwner(c), row=await readPrivate(c,"drive",user);
    const current=await openPrivate(c,"drive",user,row,empty);
    return c.json(describe(current,row?.revision??0,row?.updated_at??0));
  });
  app.patch(base,async c=>{
    return saveDrives(c,driveBrowserOwner(c),await json(c,131072));
  });
  app.get(base+"/device",async c=>{
    const a=privateDeviceOwner(c), row=await readPrivate(c,"drive",a.id), rev=row?.revision??0;
    if (await deviceTag(c,"drives-1",rev)) return c.body(null,304);
    const profile=await openPrivate(c,"drive",a.id,row,empty);
    return c.json({schemaVersion:1,revision:rev,drives:profile});
  });
}
