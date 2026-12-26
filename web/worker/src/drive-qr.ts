import type { Hono } from "hono";
import { actor, fail, json, one, revision, sql, token, type AppEnv, type C, type Environ } from "./common";
import { rate } from "./auth";
import { credential, saveDrives, type Drive } from "./drive-settings";
import { driveBrowserOwner, openPrivate, readPrivate, sealPrivate } from "./private-settings";
import { startCloud, pollCloud } from "./drive-qr-cloud";
import { startPan, pollPan } from "./drive-qr-pan";
import { startUcTv, pollUcTv, exchangeUcTv } from "./drive-qr-uctv";
import type { QrStart, QrPoll, QrState, UcTvGrant } from "./drive-qr-http";

const base = "/api/v2/me/drive-settings/qr";
const ttl = 180000;
type Provider = readonly [
  (drive:string,env:Environ)=>Promise<QrStart>,
  (drive:string,state:QrState,env:Environ)=>Promise<QrPoll>
];
const providers = {
  uc_tv:[startUcTv,pollUcTv],
  quark: [startCloud, pollCloud], uc: [startCloud, pollCloud], baidu: [startCloud, pollCloud],
  ali: [startPan, pollPan], "115": [startPan, pollPan], "123": [startPan, pollPan],
} as const satisfies Partial<Record<Drive,Provider>>;
type Session = {
  user_id: string; family: string; id: string; drive: keyof typeof providers; revision: number;
  status: "starting" | "waiting" | "scanned" | "confirmed"; expires_at: number;
  ciphertext: string; next_poll: number;
};
const matches = "user_id=? AND family=? AND id=?";
const identity = (row:Session) => [row.user_id, row.family, row.id] as const;

// Bind transient ciphertext to a different context from permanent drive settings.
// A confirmed grant cannot be moved to another user, browser, drive or QR request.
function context(row:Session, confirmed:boolean) {
  return JSON.stringify(["drive-qr-v1",...identity(row),row.drive,row.expires_at,confirmed]);
}
function unseal<T>(c:C,row:Session) {
  return openPrivate<T>(c,"drive",context(row,row.status==="confirmed"),
    {...row,updated_at:0},()=>fail(410,"qr_expired"));
}
function remove(c:C,ids:readonly string[]) {
  return sql(c.env,"DELETE FROM drive_qr_sessions WHERE "+matches,...ids).run();
}
async function lookup(c:C) {
  const owner = driveBrowserOwner(c), body = await json(c,256);
  if (Object.keys(body).length!==1 || typeof body.id!=="string" || !/^[a-f0-9]{64}$/.test(body.id))
    fail(400,"qr_invalid");
  return [owner,actor(c).family,body.id] as const;
}

export function driveQrRoutes(app:Hono<AppEnv>) {
  app.post(base+"/start",async c=>{
    const user = driveBrowserOwner(c), body = await json(c,512);
    const tv = body.drive==="uc_tv";
    if (Object.keys(body).length!==(tv?3:2) || (tv && body.acceptExchange!==true) ||
        typeof body.drive!=="string" || !Object.hasOwn(providers,body.drive))
      fail(400,"qr_invalid");
    if (tv && (!c.env.UC_TV_CLIENT_ID || !c.env.UC_TV_SIGN_KEY)) fail(503,"qr_unconfigured");
    const drive = body.drive as keyof typeof providers;
    const rev = revision(body.revision), profile = await readPrivate(c,"drive",user);
    if ((profile?.revision??0)!==rev) fail(409,"conflict");
    await openPrivate(c,"drive",user,profile,()=>({}));
    await rate(c,"drive-qr-"+user);
    const row:Session = {user_id:user,family:actor(c).family,id:token(),drive,revision:rev,
      expires_at:Date.now()+ttl,next_poll:0,status:"starting",ciphertext:""};
    // Reserve before networking. A delayed start response cannot replace a later scan.
    await sql(c.env,`INSERT INTO drive_qr_sessions(user_id,family,id,drive,revision,expires_at,next_poll,status,ciphertext)
      VALUES(?,?,?,?,?,?,0,'starting','') ON CONFLICT(user_id,family) DO UPDATE SET
      id=excluded.id,drive=excluded.drive,revision=excluded.revision,expires_at=excluded.expires_at,
      next_poll=0,status='starting',ciphertext=''`,...identity(row),drive,rev,row.expires_at).run();
    let started:QrStart;
    try {
      started = await providers[drive][0](drive,c.env);
      if ("qr" in started ? tv || !started.qr || started.qr.length>2048 : !tv || !started.qrImage) throw Error();
    } catch {
      await remove(c,identity(row));
      return fail(502,"qr_unavailable");
    }
    const sealed = await sealPrivate(c,"drive",context(row,false),rev,started.state);
    const saved = await sql(c.env,`UPDATE drive_qr_sessions SET status='waiting',ciphertext=?
      WHERE ${matches} AND expires_at>?`,sealed,...identity(row),Date.now()).run();
    if (!saved.meta.changes) fail(410,"qr_expired");
    const image = "qrImage" in started ? {qrImage:started.qrImage} : {qr:started.qr};
    return c.json({id:row.id,...image,expiresAt:row.expires_at});
  });

  app.post(base+"/poll",async c=>{
    const ids = await lookup(c), now = Date.now();
    const row: Session|null = await one(c.env,"SELECT * FROM drive_qr_sessions WHERE "+matches,...ids);
    if (!row || row.expires_at<=now) {
      if (row) await remove(c,ids);
      return c.json({status:"expired"});
    }
    if (row.status==="confirmed") return c.json({status:"confirmed"});
    if (row.status==="starting" || row.next_poll>now) return c.json({status:"waiting"});
    const state = await unseal<QrState>(c,row);
    // Single-use provider tickets must never be exchanged by two concurrent polls.
    const lease = now + 60000;
    const locked = await sql(c.env,`UPDATE drive_qr_sessions SET next_poll=? WHERE ${matches}
      AND status IN ('waiting','scanned') AND next_poll<=? AND expires_at>?`,lease,...ids,now,now).run();
    if (!locked.meta.changes) fail(429,"qr_busy");
    let result:QrPoll;
    try {
      result = await providers[row.drive][1](row.drive,state,c.env);
      if (result.status==="confirmed") {
        if (("ucTv" in result) !== (row.drive==="uc_tv")) throw Error();
        if ("credential" in result) result.credential = credential(row.drive,result.credential);
      }
    } catch {
      await remove(c,ids);
      return fail(502,"qr_unavailable");
    }
    if (result.status==="cancelled" || result.status==="expired" || Date.now()>=row.expires_at) {
      await remove(c,ids);
      return c.json({status:result.status==="cancelled"?"cancelled":"expired"});
    }
    const confirmed = result.status==="confirmed";
    const status = row.status==="scanned" && !confirmed ? "scanned" : result.status;
    const encrypted = result.status==="confirmed"
      ? await sealPrivate(c,"drive",context(row,true),row.revision,result)
      : row.ciphertext;
    const saved = await sql(c.env,`UPDATE drive_qr_sessions SET status=?,ciphertext=?,next_poll=?
      WHERE ${matches} AND next_poll=? AND expires_at>?`,status,encrypted,now+2000,...ids,lease,Date.now()).run();
    return c.json({status:saved.meta.changes ? status : "expired"});
  });

  app.post(base+"/cancel",async c=>{
    await remove(c,await lookup(c));
    return c.json({status:"cancelled"});
  });

  app.post(base+"/save",async c=>{
    const ids = await lookup(c);
    // Claim once. Cancellation, another start and expiry all prevent later writes.
    const row: Session|null = await one(c.env,`DELETE FROM drive_qr_sessions WHERE ${matches}
      AND status='confirmed' AND expires_at>? RETURNING *`,...ids,Date.now());
    if (!row) return fail(410,"qr_expired");
    let value: string;
    if (row.drive==="uc_tv") {
      // Cancellation and stale revisions must not send an authorization code
      // to the third-party exchange. saveDrives checks again after networking.
      const profile = await readPrivate(c,"drive",ids[0]);
      if ((profile?.revision??0)!==row.revision) fail(409,"conflict");
      const grant = await unseal<{ucTv:UcTvGrant}>(c,row);
      try { value=credential("uc_tv",await exchangeUcTv(grant.ucTv)); }
      catch { return fail(502,"qr_exchange_failed"); }
    } else {
      value=(await unseal<{credential:string}>(c,row)).credential;
    }
    return saveDrives(c,ids[0],{revision:row.revision,drives:{[row.drive]:value}});
  });
}
