import type { Hono } from "hono";
import {
  type AppEnv, type C, actor, digest, fail, id, json, one, sql, textField, token,
} from "./common";

const ttl = 180000;
const hex = (v: unknown): string => {
  if (typeof v !== "string" || !/^[0-9a-f]{64}$/.test(v)) fail(400, "invalid");
  return v;
};

// The exchange is polled while the QR is visible. Separate limits keep it
// independent of password login and of the less frequent ticket creation.
async function limit(c: C, operation: string, max: number, subject: string) {
  const key = await digest("tv-login:" + operation + ":" + subject);
  const bucket = Math.floor(Date.now() / 60000);
  const r = await one(c.env,
    "INSERT INTO auth_attempts(subject,bucket,n) VALUES(?,?,1) ON CONFLICT(subject) DO UPDATE SET n=CASE WHEN bucket=excluded.bucket THEN n+1 ELSE 1 END,bucket=excluded.bucket RETURNING n",
    key, bucket);
  if (r.n > max) fail(429, "rate_limited");
}
const ip = (c: C) => c.req.header("CF-Connecting-IP") || "local";

// A refreshed approver session retains its family. Logout, password changes,
// account disablement and device revocation must all invalidate an approval.
const liveApproval = `EXISTS (
  SELECT 1 FROM users u
  JOIN devices d ON d.id=t.approver_device AND d.user_id=u.id
  JOIN sessions s ON s.user_id=u.id AND s.device_id=d.id AND s.family=t.approver_family
  WHERE u.id=t.user_id AND u.role='vip' AND u.enabled=1 AND u.session_version=t.user_version
    AND d.revoked=0 AND d.kind IN ('android_phone','android_pad','ios_phone','ios_pad')
    AND s.revoked=0 AND s.version=u.session_version AND s.refresh_until>?
)`;

// These routes precede the normal authentication middleware.
export function tvLoginPublicRoutes(app: Hono<AppEnv>) {
  app.post("/api/v2/auth/tv/start", async (c) => {
    await limit(c, "start", 20, ip(c));
    const installation = textField((await json(c, 2048)).installationId, 128);
    const ticket = token(), secret = token(), now = Date.now(), expiresAt = now + ttl;
    await c.env.DB.batch([
      sql(c.env, "DELETE FROM tv_login_tickets WHERE expires_at<=?", now),
      sql(c.env, "INSERT INTO tv_login_tickets(ticket_hash,secret_hash,installation,expires_at) VALUES(?,?,?,?)",
        await digest(ticket), await digest(secret), installation, expiresAt),
    ]);
    return c.json({ ticket, secret, expiresAt });
  });

  app.post("/api/v2/auth/tv/exchange", async (c) => {
    await limit(c, "exchange", 600, ip(c));
    const b = await json(c, 2048);
    const ticketHash = await digest(hex(b.ticket)), secretHash = await digest(hex(b.secret));
    const now = Date.now();
    const grant = await one(c.env,
      "SELECT t.user_id,t.expires_at,t.consumed_at,u.username,u.role FROM tv_login_tickets t LEFT JOIN users u ON u.id=t.user_id WHERE t.ticket_hash=? AND t.secret_hash=?",
      ticketHash, secretHash);
    if (!grant || grant.expires_at <= now || grant.consumed_at !== null) fail(410, "ticket_unavailable");
    if (!grant.user_id) return c.json({ status: "pending" }, 202);

    const nonce = token(), access = token(), refresh = token(), csrf = token(), sid = id();
    const result = await c.env.DB.batch([
      // Claim, create the TV device and create its independent session in one
      // D1 transaction. Concurrent exchanges cannot both claim the ticket.
      sql(c.env, `UPDATE tv_login_tickets AS t SET consumed_at=?,consume_nonce=?
        WHERE t.ticket_hash=? AND t.secret_hash=? AND t.expires_at>? AND t.consumed_at IS NULL
          AND ${liveApproval}
          AND NOT EXISTS (SELECT 1 FROM devices d WHERE d.user_id=t.user_id
            AND d.installation=t.installation AND (d.kind!='android_tv' OR d.revoked!=0))`,
        now, nonce, ticketHash, secretHash, now, now),
      sql(c.env, `INSERT INTO devices(id,user_id,installation,kind,last_seen)
        SELECT ?,user_id,installation,'android_tv',? FROM tv_login_tickets WHERE consume_nonce=?
        ON CONFLICT(user_id,installation) DO UPDATE SET last_seen=excluded.last_seen
        WHERE devices.kind='android_tv' AND devices.revoked=0`, id(), now, nonce),
      sql(c.env, `INSERT INTO sessions(id,user_id,device_id,family,version,access_hash,refresh_hash,csrf_hash,access_until,refresh_until,revoked)
        SELECT ?,u.id,d.id,?,u.session_version,?,?,?,?,?,0
        FROM tv_login_tickets t JOIN users u ON u.id=t.user_id
        JOIN devices d ON d.user_id=t.user_id AND d.installation=t.installation
        WHERE t.consume_nonce=? AND d.kind='android_tv' AND d.revoked=0`,
        sid, id(), await digest(access), await digest(refresh), await digest(csrf),
        now + 900000, now + 30 * 86400000, nonce),
      sql(c.env, "SELECT device_id FROM sessions WHERE id=?", sid),
    ]);
    if (!result[0].meta.changes || !result[2].meta.changes) fail(410, "ticket_unavailable");
    const did = (result[3].results[0] as { device_id: string }).device_id;
    return c.json({
      accessToken: access, refreshToken: refresh, expiresIn: 900,
      user: { id: grant.user_id, username: grant.username, role: grant.role }, deviceId: did,
    });
  });
}

// Registered after the authentication middleware. Only an existing signed-in
// phone or tablet can approve a TV. Approval never returns the TV credentials.
export function tvLoginApproveRoutes(app: Hono<AppEnv>) {
  app.post("/api/v2/auth/tv/approve", async (c) => {
    const a = actor(c);
    if (a.role !== "vip" || !a.device_id || !["android_phone","android_pad","ios_phone","ios_pad"].includes(a.kind || ""))
      fail(403, "mobile_device_required");
    await limit(c, "approve", 60, a.device_id);
    const ticketHash = await digest(hex((await json(c, 2048)).ticket)), now = Date.now();
    const result = await sql(c.env, `UPDATE tv_login_tickets AS t
      SET user_id=?,approver_device=?,approver_family=?,user_version=(
        SELECT session_version FROM users WHERE id=?)
      WHERE ticket_hash=? AND user_id IS NULL AND consumed_at IS NULL AND expires_at>?
        AND EXISTS (SELECT 1 FROM sessions s JOIN users u ON u.id=s.user_id
          JOIN devices d ON d.id=s.device_id AND d.user_id=u.id
          WHERE s.id=? AND s.user_id=? AND s.device_id=? AND s.revoked=0
            AND s.version=u.session_version AND s.access_until>? AND u.role='vip' AND u.enabled=1 AND d.revoked=0
            AND d.kind IN ('android_phone','android_pad','ios_phone','ios_pad'))`,
      a.id, a.device_id, a.family, a.id, ticketHash, now, a.session_id, a.id, a.device_id, now).run();
    if (!result.meta.changes) fail(410, "ticket_unavailable");
    return c.json({ ok: true });
  });
}
