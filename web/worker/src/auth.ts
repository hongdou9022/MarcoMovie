import { Hono } from "hono";
import { getCookie, setCookie, deleteCookie } from "hono/cookie";
import { switchAccount, forgetAccounts } from "./web-accounts";
import { kinds } from "./domain.mjs";
import { tvLoginPublicRoutes, tvLoginApproveRoutes } from "./tv-login";
import {
  type C,
  type AppEnv,
  type Actor,
  one,
  rows,
  sql,
  actor,
  admin,
  audit,
  fail,
  flag,
  json,
  textField,
  token,
  digest,
  constant,
  id,
} from "./common";
async function password(raw: string, salt: string) {
  const input = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(raw),
    "PBKDF2",
    false,
    ["deriveBits"],
  );
  const b = await crypto.subtle.deriveBits(
    {
      name: "PBKDF2",
      salt: new TextEncoder().encode(salt),
      iterations: 100000,
      hash: "SHA-256",
    },
    input,
    256,
  );
  return (
    "pbkdf2-sha256$100000$" +
    salt +
    "$" +
    Array.from(new Uint8Array(b), (x) => x.toString(16).padStart(2, "0")).join(
      "",
    )
  );
}
async function newHash(p: unknown) {
  if (typeof p !== "string" || p.length < 7 || p.length > 256)
    fail(400, "password_policy");
  return password(p, token());
}
async function passwordUser(c: C, b: Record<string, unknown>, switching = false) {
  const name = textField(b.username, 80);
  if (typeof b.password !== "string" || b.password.length > 256)
    fail(switching ? 403 : 401, switching ? "bad_credentials" : "unauthenticated");
  const u = await one(c.env, "SELECT * FROM users WHERE username=?", name);
  const expected =
    u?.password_hash ||
    "pbkdf2-sha256$100000$" + "0".repeat(64) + "$" + "0".repeat(64);
  const computed = await password(b.password, expected.split("$")[2]);
  if (!(await constant(computed, expected)) || !u?.enabled)
    fail(switching ? 403 : 401, switching ? "bad_credentials" : "unauthenticated");
  return u;
}
const cookie = "__Host-ct-session",
  rcookie = "__Host-ct-refresh";
const now = () => Date.now();
export async function rate(c: C, op: string) {
  const ip = c.req.header("CF-Connecting-IP") || "local";
  const b = Math.floor(now() / 60000),
    key = await digest(op + ":" + ip);
  const r = await one(
    c.env,
    `INSERT INTO auth_attempts(subject,bucket,n) VALUES(?,?,1) ON CONFLICT(subject) DO UPDATE SET n=CASE WHEN bucket=excluded.bucket THEN n+1 ELSE 1 END,bucket=excluded.bucket RETURNING n`,
    key,
    b,
  );
  if (r.n > 20) fail(429, "rate_limited");
}
const sameOrigin = (c: C) =>
  c.req.header("origin") === new URL(c.req.url).origin;
function credentials(
  c: C,
  access: string,
  refresh: string,
  csrf: string,
  web: boolean,
) {
  if (!web)
    return { accessToken: access, refreshToken: refresh, expiresIn: 900 };
  for (const [name, value, ttl] of [
    [cookie, access, 900],
    [rcookie, refresh, 30 * 86400],
  ] as const)
    setCookie(c, name, value, {
      secure: true,
      path: "/",
      httpOnly: true,
      sameSite: "Strict",
      maxAge: ttl,
    });
  return { csrf, expiresIn: 900 };
}
export async function session(c: C) {
  const bearer = c.req.header("Authorization");
  // Web cookies and device tokens are bound to different session types.
  const native = bearer !== undefined;
  if (native && !bearer.startsWith("Bearer ")) fail(401, "unauthenticated");
  const t = native ? bearer.slice(7) : getCookie(c, cookie);
  if (!t || t.length !== 64) fail(401, "unauthenticated");
  const u = await one(
    c.env,
    `SELECT u.id,u.username,u.role,u.mode_revision,s.id AS session_id,s.csrf_hash,s.family,s.device_id,d.kind FROM sessions s JOIN users u ON s.user_id=u.id LEFT JOIN devices d ON d.id=s.device_id WHERE s.access_hash=? AND s.revoked=0 AND u.enabled=1 AND s.version=u.session_version AND s.access_until>? AND (s.device_id IS NULL OR (u.role='vip' AND d.user_id=s.user_id AND d.revoked=0))`,
    await digest(t),
    now(),
  );
  if (!u || (u.device_id !== null) !== native) fail(401, "unauthenticated");
  if (!native && c.req.header("X-CloudTV-Account") && c.req.header("X-CloudTV-Account") !== u.id)
    fail(409, "account_changed");
  if (!native && !["GET", "HEAD"].includes(c.req.method)) {
    if (
      !sameOrigin(c) ||
      !(await constant(
        await digest(c.req.header("X-CSRF-Token") || ""),
        u.csrf_hash,
      ))
    )
      fail(403, "csrf");
  }
  c.set("actor", u as Actor);
}
export function authRoutes(app: Hono<AppEnv>) {
  tvLoginPublicRoutes(app);
  app.get("/api/v2/bootstrap/status", async (c) => {
    const state = await one(c.env,
      "SELECT EXISTS(SELECT 1 FROM bootstrap) OR EXISTS(SELECT 1 FROM users WHERE role='admin') AS initialized");
    return c.json({ initialized: Boolean(state?.initialized) });
  });

  app.post("/api/v2/bootstrap", async (c) => {
    await rate(c, "bootstrap");
    if (!c.env.BOOTSTRAP_SECRET || c.env.BOOTSTRAP_SECRET.length < 32)
      fail(503, "bootstrap_not_configured");
    if (
      !(await constant(
        c.req.header("Authorization") || "",
        "Bearer " + c.env.BOOTSTRAP_SECRET,
      ))
    )
      fail(403, "forbidden");
    const b = await json(c);
    const uid = id(),
      name = textField(b.username, 80),
      hash = await newHash(b.password);
    try {
      await c.env.DB.batch([
        sql(c.env, "INSERT INTO bootstrap(singleton,mode) VALUES(1,'manual')"),
        sql(
          c.env,
          "INSERT INTO users(id,username,role,password_hash,created_at) VALUES(?,?,'admin',?,?)",
          uid,
          name,
          hash,
          now(),
        ),
        audit(c.env, uid, "bootstrap", uid),
      ]);
    } catch (error) {
      const state = await one(c.env,
        "SELECT EXISTS(SELECT 1 FROM bootstrap) OR EXISTS(SELECT 1 FROM users WHERE role='admin') AS initialized");
      if (state?.initialized) fail(409, "already_initialized");
      throw error;
    }
    return c.json({ id: uid }, 201);
  });
  app.post("/api/v2/auth/login", async (c) => {
    await rate(c, "login");
    const b = await json(c);
    const web = b.clientKind === undefined;
    if (web && !sameOrigin(c)) fail(403, "csrf");
    const u = await passwordUser(c, b);
    let did = null;
    if (!web) {
      if (u.role !== "vip") fail(403, "vip_required");
      if (!kinds.includes(b.clientKind)) fail(400, "invalid_kind");
      const install = textField(b.installationId, 128);
      await sql(
        c.env,
        "INSERT INTO devices(id,user_id,installation,kind,last_seen) VALUES(?,?,?,?,?) ON CONFLICT(user_id,installation) DO UPDATE SET last_seen=excluded.last_seen WHERE kind=excluded.kind AND revoked=0",
        id(),
        u.id,
        install,
        b.clientKind,
        now(),
      ).run();
      const dev = await one(
        c.env,
        "SELECT * FROM devices WHERE user_id=? AND installation=?",
        u.id,
        install,
      );
      if (!dev || dev.revoked || dev.kind !== b.clientKind)
        fail(403, "device_unavailable");
      did = dev.id;
    }
    const access = token(),
      refresh = token(),
      csrf = token();
    await sql(
      c.env,
      "INSERT INTO sessions VALUES(?,?,?,?,?,?,?,?,?,?,0)",
      id(),
      u.id,
      did,
      id(),
      u.session_version,
      await digest(access),
      await digest(refresh),
      await digest(csrf),
      now() + 900000,
      now() + 30 * 86400000,
    ).run();
    if (web) await forgetAccounts(c);
    return c.json({
      ...credentials(c, access, refresh, csrf, web),
      user: { id: u.id, username: u.username, role: u.role },
      deviceId: did,
    });
  });
  app.post("/api/v2/auth/refresh", async (c) => {
    await rate(c, "refresh");
    const browser = getCookie(c, rcookie);
    const t = browser || (await json(c)).refreshToken;
    if (browser && !sameOrigin(c)) fail(403, "csrf");
    if (typeof t !== "string" || t.length !== 64) fail(401, "unauthenticated");
    const s = await one(
      c.env,
      "SELECT s.*,u.enabled,u.role,u.session_version,d.revoked AS device_revoked,d.user_id AS device_owner FROM sessions s JOIN users u ON u.id=s.user_id LEFT JOIN devices d ON d.id=s.device_id WHERE refresh_hash=?",
      await digest(t),
    );
    if (!s || (s.device_id === null) !== Boolean(browser) ||
        (s.device_id !== null && (s.role !== "vip" || s.device_owner !== s.user_id)))
      fail(401, "unauthenticated");
    if (browser && c.req.header("X-CloudTV-Account") && c.req.header("X-CloudTV-Account") !== s.user_id)
      fail(409, "account_changed");
    if (s.revoked) {
      await sql(
        c.env,
        "UPDATE sessions SET revoked=1 WHERE family=?",
        s.family,
      ).run();
      fail(401, "refresh_reused");
    }
    if (
      !s.enabled ||
      s.device_revoked ||
      s.version !== s.session_version ||
      s.refresh_until <= now()
    )
      fail(401, "expired");
    const a = token(),
      r = token(),
      csrf = token(),
      sid = id();
    const result = await c.env.DB.batch([
      sql(
        c.env,
        "INSERT INTO sessions SELECT ?,user_id,device_id,family,version,?,?,?, ?,refresh_until,0 FROM sessions WHERE id=? AND revoked=0",
        sid,
        await digest(a),
        await digest(r),
        await digest(csrf),
        now() + 900000,
        s.id,
      ),
      sql(c.env, "UPDATE sessions SET revoked=1 WHERE id=?", s.id),
    ]);
    if (!result[0].meta.changes) {
      await sql(
        c.env,
        "UPDATE sessions SET revoked=1 WHERE family=?",
        s.family,
      ).run();
      fail(401, "refresh_reused");
    }
    return c.json(credentials(c, a, r, csrf, !!browser));
  });
  app.use("/api/v2/*", async (c, next) => {
    const pieces = c.req.path.split("/");
    const method = c.req.method === "HEAD" ? "GET" : c.req.method;
    const known = app.routes.some((r) => {
      if (r.method !== method) return false;
      const a = r.path.split("/");
      return (
        a.length === pieces.length &&
        a.every(
          (s, i) =>
            s === pieces[i] || (s.startsWith(":") && pieces[i].length > 0),
        )
      );
    });
    if (!known) fail(404, "not_found");
    await session(c);
    await next();
  });
  tvLoginApproveRoutes(app);
  app.post("/api/v2/auth/switch", async (c) => {
    if (actor(c).device_id !== null) fail(403, "forbidden");
    const b = await json(c);
    if ("clientKind" in b) fail(400, "invalid");
    const direct = "id" in b;
    if (direct && Object.keys(b).length !== 1) fail(400, "invalid");
    await rate(c, direct ? "switch" : "login");
    const auth = await switchAccount(c, getCookie(c, rcookie), direct
      ? { id: textField(b.id) }
      : await passwordUser(c, b, true));
    return c.json({
      ...credentials(c, auth.access, auth.refresh, auth.csrf, true),
      user: auth.user,
    });
  });
  app.post("/api/v2/me/password", async (c) => {
    const a = actor(c),
      b = await json(c),
      u = await one(c.env, "SELECT password_hash FROM users WHERE id=?", a.id);
    if (
      typeof b.currentPassword !== "string" ||
      b.currentPassword.length > 256 ||
      !u ||
      !(await constant(
        await password(b.currentPassword, u.password_hash.split("$")[2]),
        u.password_hash,
      ))
    )
      fail(403, "invalid_credentials");
    const next = await newHash(b.newPassword),
      ret = await c.env.DB.batch([
        sql(
          c.env,
          "UPDATE users SET password_hash=?,session_version=session_version+1 WHERE id=? AND password_hash=?",
          next,
          a.id,
          u.password_hash,
        ),
        sql(
          c.env,
          "DELETE FROM feed_tokens WHERE user_id=? AND EXISTS(SELECT 1 FROM users WHERE id=? AND password_hash=?)",
          a.id,
          a.id,
          next,
        ),
        audit(c.env, a.id, "password_changed", a.id),
      ]);
    if (!ret[0].meta.changes) fail(409, "conflict");
    if (a.device_id === null) await forgetAccounts(c, a.family);
    return c.json({ requiresLogin: true });
  });
  app.get("/api/v2/me", async (c) => {
    const a = actor(c);
    return c.json({
      id: a.id,
      username: a.username,
      role: a.role,
      kind: a.kind,
      deviceId: a.device_id,
      modeRevision: a.mode_revision,
      ...(a.device_id && a.kind ? {libraryRevision:c.env.LIBRARY_SYNC_ENABLED==='1' && (c.env.LIBRARY_PAGE_SECRET?.length??0)>=32 ? Number((await one(c.env,'SELECT revision FROM library_state WHERE user_id=?',a.id))?.revision??0):0}:{}),
    });
  });
  app.post("/api/v2/auth/logout", async (c) => {
    await sql(
      c.env,
      "UPDATE sessions SET revoked=1 WHERE family=?",
      actor(c).family,
    ).run();
    if (actor(c).device_id === null) await forgetAccounts(c, actor(c).family);
    for (const k of [cookie, rcookie])
      deleteCookie(c, k, { path: "/", secure: true });
    return c.json({ ok: true });
  });
  app.get("/api/v2/admin/users", async (c) => {
    admin(c);
    return c.json(
      await rows(
        c.env,
        "SELECT id,username,role,enabled FROM users ORDER BY username",
      ),
    );
  });
  app.post("/api/v2/admin/users", async (c) => {
    admin(c);
    const b = await json(c),
      uid = id();
    if (b.role !== undefined && b.role !== "vip") fail(400, "invalid_role");
    const hash = await newHash(b.password);
    await c.env.DB.batch([
      sql(
        c.env,
        "INSERT INTO users(id,username,role,enabled,password_hash,created_at) VALUES(?,?,?,?,?,?)",
        uid,
        textField(b.username, 80),
        "vip",
        b.enabled === undefined ? 1 : flag(b.enabled),
        hash,
        now(),
      ),
      audit(c.env, actor(c).id, "create_user", uid),
    ]);
    return c.json({ id: uid }, 201);
  });
  app.patch("/api/v2/admin/users/:id", async (c) => {
    admin(c);
    const uid = c.req.param("id"), b = await json(c);
    if (b.role !== undefined) fail(400, "invalid_role");
    if (b.password !== undefined || b.newPassword !== undefined)
      fail(400, "use_password_reset");
    const old = await one(c.env, "SELECT role FROM users WHERE id=?", uid);
    if (!old) fail(404, "not_found");
    if (old.role !== "vip") fail(403, "admin_immutable");
    if (b.enabled === undefined) fail(400, "invalid_enabled");
    await c.env.DB.batch([
      sql(c.env,
        "UPDATE users SET enabled=?,session_version=session_version+1,mode_revision=mode_revision+1 WHERE id=? AND role='vip'",
        flag(b.enabled), uid),
      sql(c.env, "DELETE FROM feed_tokens WHERE user_id=?", uid),
      audit(c.env, actor(c).id, "update_user", uid),
    ]);
    return c.json({ ok: true });
  });
  app.post("/api/v2/admin/users/:id/password", async (c) => {
    admin(c);
    const uid = c.req.param("id");
    const target = await one(c.env, "SELECT role FROM users WHERE id=?", uid);
    if (!target) fail(404, "not_found");
    if (target.role !== "vip" || uid === actor(c).id) fail(403, "admin_immutable");
    const hash = await newHash((await json(c)).newPassword);
    const result = await c.env.DB.batch([
      sql(c.env,
        "UPDATE users SET password_hash=?,session_version=session_version+1 WHERE id=? AND role='vip'",
        hash, uid),
      sql(c.env, "UPDATE sessions SET revoked=1 WHERE user_id=? AND EXISTS(SELECT 1 FROM users WHERE id=? AND role='vip')", uid, uid),
      audit(c.env, actor(c).id, "reset_member_password", uid),
    ]);
    if (!result[0].meta.changes) fail(404, "not_found");
    return c.json({ ok: true });
  });
  app.delete("/api/v2/admin/users/:id", async (c) => {
    admin(c);
    const uid = c.req.param("id");
    const target = await one(c.env, "SELECT role FROM users WHERE id=?", uid);
    if (!target) fail(404, "not_found");
    if (target.role !== "vip") fail(403, "admin_immutable");
    const result = await c.env.DB.batch([
      sql(c.env, "DELETE FROM users WHERE id=? AND role='vip'", uid),
      audit(c.env, actor(c).id, "delete_user", uid),
    ]);
    if (!result[0].meta.changes) fail(404, "not_found");
    return c.json({ ok: true });
  });

  app.get("/api/v2/me/devices", async (c) =>
    c.json(
      await rows(
        c.env,
        "SELECT id,kind,last_seen,revoked FROM devices WHERE user_id=?",
        actor(c).id,
      ),
    ),
  );
  app.delete("/api/v2/me/devices/:id", async (c) => {
    const did = c.req.param("id"),
      u = actor(c).id;
    const exists = await one(
      c.env,
      "SELECT id FROM devices WHERE id=? AND user_id=?",
      did,
      u,
    );
    if (!exists) fail(404, "not_found");
    await c.env.DB.batch([
      sql(
        c.env,
        "UPDATE devices SET revoked=1 WHERE id=? AND user_id=?",
        did,
        u,
      ),
      sql(
        c.env,
        "UPDATE sessions SET revoked=1 WHERE user_id=? AND device_id=?",
        u,
        did,
      ),
      sql(c.env, "DELETE FROM pairs WHERE mobile_id=? OR tv_id=?", did, did),
      sql(
        c.env,
        "DELETE FROM pair_tickets WHERE tv_id=? OR claimed_id=?",
        did,
        did,
      ),
      audit(c.env, u, "revoke_device", did),
    ]);
    return c.json({ ok: true });
  });
}
