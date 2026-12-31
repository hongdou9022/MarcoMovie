import { deleteCookie, getCookie, setCookie } from "hono/cookie";
import { type C, actor, digest, fail, id, rows, sql, token } from "./common";

// Four inactive web sessions in MRU order. A selector is neither an access nor
// a refresh token. It is usable only with the active browser family + CSRF.
// A normal refresh retains the family. Every switch rebinds the retained slots.
const cookie = "__Host-ct-accounts";
const flags = { secure: true, httpOnly: true, path: "/", sameSite: "Strict" } as const;
const hash = async (family: string, slot: string) =>
  "switch:" + await digest(family + ":" + slot);
async function slots(c: C, family: string) {
  const values = (getCookie(c, cookie) || "").split(".").slice(0, 4);
  return Promise.all([...new Set(values)].filter(s => /^[a-f0-9]{64}$/.test(s))
    .map(async key => ({ key, hash: await hash(family, key) })));
}

export async function forgetAccounts(c: C, family?: string) {
  if (!getCookie(c, cookie)) return;
  if (family) {
    const parked = await slots(c, family);
    if (parked.length) await sql(c.env,
      `UPDATE sessions SET revoked=1 WHERE device_id IS NULL AND refresh_hash IN (${parked.map(() => "?")})`,
      ...parked.map(s => s.hash)).run();
  }
  deleteCookie(c, cookie, flags);
}

type Target = { id: string; password_hash?: string; session_version?: number };
export async function switchAccount(c: C, refreshCookie: string | undefined, target: Target) {
  const active = actor(c);
  if (target.id === active.id) fail(400, "same_account");
  if (!refreshCookie || refreshCookie.length !== 64) fail(401, "unauthenticated");
  const parked = await slots(c, active.family);
  const records = parked.length ? await rows(c.env, `
    SELECT s.refresh_hash,s.id,s.user_id,s.family,s.refresh_until,s.version
    FROM sessions s JOIN users u ON u.id=s.user_id
    WHERE s.refresh_hash IN (${parked.map(() => "?")}) AND s.access_until=0 AND s.device_id IS NULL
      AND s.revoked=0 AND u.enabled=1 AND s.version=u.session_version AND s.refresh_until>?`,
    ...parked.map(s => s.hash), Date.now()) : [];
  const previous = records.find(s => s.user_id === target.id);
  const direct = !target.password_hash;
  if (direct && !previous) fail(409, "login_required");

  const family = direct ? previous.family : id();
  const issued = id(), access = token(), refresh = token(), csrf = token(), key = token();
  const now = Date.now();
  const until = direct ? previous.refresh_until : now + 30*86400000;
  // The first INSERT gates every subsequent write in this atomic D1 batch.
  // Recheck both sessions so a concurrent switch, logout or password reset wins.
  const success = "EXISTS(SELECT 1 FROM sessions WHERE id=?)";
  const batch = [sql(c.env, `INSERT INTO sessions
    SELECT ?,u.id,NULL,?,u.session_version,?,?,?,?,?,0 FROM users u
    WHERE u.id=? AND u.enabled=1 AND u.session_version=? AND
      ${direct ? `EXISTS(SELECT 1 FROM sessions WHERE user_id=u.id AND id=? AND refresh_hash=?
        AND device_id IS NULL AND revoked=0 AND version=u.session_version AND refresh_until>?)`
        : "u.password_hash=?"}
      AND EXISTS(SELECT 1 FROM sessions s JOIN users a ON a.id=s.user_id
        WHERE s.id=? AND s.revoked=0 AND s.device_id IS NULL AND s.refresh_hash=?
        AND s.access_until>? AND s.refresh_until>? AND a.enabled=1 AND s.version=a.session_version)
    RETURNING user_id AS id,(SELECT username FROM users WHERE id=user_id) AS username,
      (SELECT role FROM users WHERE id=user_id) AS role`,
    issued, family, await digest(access), await digest(refresh), await digest(csrf),
    Math.min(now + 900000, until), until,
    target.id, direct ? previous.version : target.session_version,
    ...(direct ? [previous.id, previous.refresh_hash, now] : [target.password_hash]),
    active.session_id, await digest(refreshCookie), now, now),
    // Retire the old tokens as on refresh. The parked replacement cannot
    // authenticate /me or /refresh. Preserve the absolute refresh expiry.
    sql(c.env, `INSERT INTO sessions SELECT ?,user_id,NULL,family,version,?,?,?,0,refresh_until,0
      FROM sessions WHERE id=? AND ${success}`,
      id(), await digest(token()), await hash(family, key), await digest(token()), active.session_id, issued),
    sql(c.env, `UPDATE sessions SET revoked=1 WHERE id=? AND ${success}`, active.session_id, issued)];
  const keys = [key];
  for (const slot of parked) {
    const row = records.find(s => s.refresh_hash === slot.hash);
    if (row && row.user_id !== target.id && keys.length < 4) {
      keys.push(slot.key);
      batch.push(sql(c.env, `UPDATE sessions SET refresh_hash=? WHERE refresh_hash=? AND ${success}`,
        await hash(family, slot.key), slot.hash, issued));
    } else {
      batch.push(sql(c.env, `UPDATE sessions SET revoked=1 WHERE refresh_hash=? AND ${success}`,
        slot.hash, issued));
    }
  }
  const [result] = await c.env.DB.batch(batch);
  const user = result.results[0];
  if (!user) fail(409, "login_required");
  setCookie(c, cookie, keys.join("."), { ...flags, maxAge: 30 * 86400 });
  return { access, refresh, csrf, user };
}
