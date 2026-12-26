import { Hono } from "hono";
import { managedDeviceOwner } from "./private-settings";
import { checkedPage, lanPairRoutes } from "./lan-pairs";
import {
  type C,
  type AppEnv,
  one,
  rows,
  sql,
  actor,
  fail,
  json,
  textField,
  id,
  token,
  digest,
  revision,
} from "./common";
import spec from "../../contracts/settings-v1.json";
const mobilenew = ["android_phone", "android_pad", "ios_phone", "ios_pad"];
type Field = {
  type: string;
  enum?: string[];
  minimum?: number;
  maximum?: number;
  default: unknown;
};
const fields = spec.portable as Record<string, Field>;
const special = spec.sameKindFields as Record<
  string,
  Field & { kinds: string[] }
>;
const specialFor = (kind: string) =>
  Object.fromEntries(
    Object.entries(special).filter(([, v]) => v.kinds.includes(kind)),
  );
function safePrefs(v: any, kind: string) {
  const supported = { ...fields, ...specialFor(kind) };
  if (!v || typeof v !== "object" || Array.isArray(v))
    fail(400, "invalid_settings");
  for (const [k, x] of Object.entries(v)) {
    if (!Object.hasOwn(supported, k)) fail(400, "unknown_setting");
    const d = supported[k];
    if (["integer", "number"].includes(d.type)) {
      if (
        typeof x !== "number" ||
        !Number.isFinite(x) ||
        x < d.minimum! ||
        x > d.maximum! ||
        (d.type === "integer" && !Number.isInteger(x))
      )
        fail(400, "invalid_setting");
    } else if (d.type === "array") {
      if (
        !Array.isArray(x) ||
        x.length > 100 ||
        !x.every((z) => typeof z === "string" && z.length <= 80)
      )
        fail(400, "invalid_setting");
    } else if (typeof x !== d.type || (d.enum && !d.enum.includes(x as string)))
      fail(400, "invalid_setting");
  }
  return v;
}
function device(c: C, kinds?: string[]) {
  const a = actor(c);
  if (!a.device_id || !a.kind || (kinds && !kinds.includes(a.kind)))
    fail(403, "wrong_device");
  return a;
}
const prefs = (r: any) => ({ ...r, fields: JSON.parse(r.fields) });
const ident = (val: any) => {
  if (
    typeof val !== "string" ||
    !val.length ||
    val.length > 128 ||
    !/^[\p{L}\p{N}_ .()\-]+$/u.test(val)
  )
    fail(400, "invalid_identifier");
  return val;
};
export function clientRoutes(app: Hono<AppEnv>) {
  lanPairRoutes(app);
  // One account-wide schedule. Device profiles have independent revisions and
  // bootstrap defaults, so this record never participates in profile inheritance.
  const scheduleOwner = (c: C) => actor(c).kind === "windows"
    ? managedDeviceOwner(c)
    : device(c, ["android_phone", "android_pad", "android_tv"]);
  app.get("/api/v2/me/series-schedule", async (c) => {
    const a = scheduleOwner(c);
    const row = await one(c.env,
      "SELECT revision,fields FROM client_settings WHERE user_id=? AND kind='series_schedule'", a.id);
    const rev = row?.revision ?? 0;
    const tag = '"' + rev + '"';
    c.header("ETag", tag);
    if (c.req.header("If-None-Match") === tag) return c.body(null, 304);
    return c.json({ revision: rev, items: row ? JSON.parse(row.fields) : [] });
  });
  app.patch("/api/v2/me/series-schedule", async (c) => {
    const a = scheduleOwner(c);
    const hdr = c.req.header("If-Match") || "";
    if (!/^"\d+"$/.test(hdr)) fail(428, "if_match_required");
    const expected = revision(Number(hdr.slice(1, -1)));
    const b = await json(c, 196608);
    if (Object.keys(b).length !== 1 || !Array.isArray(b.items) || b.items.length > 200)
      fail(400, "invalid_schedule");
    const titles = new Set<string>();
    for (const item of b.items) {
      if (!item || typeof item !== "object" || Array.isArray(item) ||
          Object.keys(item).some(k => !["title", "days", "site", "vod", "year"].includes(k)) ||
          typeof item.title !== "string" || item.title.trim() !== item.title ||
          !item.title || item.title.length > 100 || /[\x00-\x1f\x7f]|:\/\//.test(item.title) ||
          titles.has(item.title) || !Number.isInteger(item.days) || item.days < 0 || item.days > 127 ||
          ("year" in item && (typeof item.year !== "string" || !/^\d{4}$/.test(item.year))) ||
          (("site" in item || "vod" in item) &&
            (typeof item.site !== "string" || !/^ct_[A-Za-z0-9_-]{1,100}$/.test(item.site) ||
             typeof item.vod !== "string" || !/^[A-Za-z0-9._-]{1,128}$/.test(item.vod))))
        fail(400, "invalid_schedule");
      titles.add(item.title);
    }
    const serialized = JSON.stringify(b.items);
    const now = Date.now();
    const result = expected === 0
      ? await one(c.env, `INSERT OR IGNORE INTO client_settings
          (user_id,kind,schema_version,revision,updated_at,fields)
          VALUES(?,'series_schedule',1,1,?,?) RETURNING revision`, a.id, now, serialized)
      : await one(c.env, `UPDATE client_settings SET fields=?,revision=revision+1,updated_at=?
          WHERE user_id=? AND kind='series_schedule' AND revision=? RETURNING revision`,
          serialized, now, a.id, expected);
    if (!result) fail(412, "precondition");
    c.header("ETag", '"' + result.revision + '"');
    return c.json({ revision: result.revision, items: b.items });
  });
  app.post("/api/v2/me/settings/bootstrap", async (c) => {
    const a = device(c),
      b = await json(c);
    const v = safePrefs(b.fields ?? b, a.kind!);
    const specific = Object.fromEntries(
      Object.entries(specialFor(a.kind!)).map(([k, f]) => [
        k,
        v[k] ?? f.default,
      ]),
    );
    const data = JSON.stringify({
      ...Object.fromEntries(
        Object.entries(fields).map(([k, f]) => [k, f.default]),
      ),
      ...specific,
      ...v,
    });
    await c.env.DB.batch([
      sql(
        c.env,
        "INSERT OR IGNORE INTO settings_roots VALUES(?,?)",
        a.id,
        a.kind,
      ),
      sql(
        c.env,
        `INSERT OR IGNORE INTO client_settings(user_id,kind,schema_version,revision,source_kind,source_revision,updated_at,fields)
 SELECT ?,?,1,1,CASE WHEN r.kind!=? THEN r.kind END,CASE WHEN r.kind!=? THEN s.revision END,?,CASE WHEN s.fields IS NULL THEN ? ELSE json_patch(json_remove(s.fields,'$.videoEngine','$.hardwareDecode','$.HDR','$.remoteNavigation','$.gestures'),?) END FROM settings_roots r LEFT JOIN client_settings s ON s.user_id=r.user_id AND s.kind=r.kind WHERE r.user_id=?`,
        a.id,
        a.kind,
        a.kind,
        a.kind,
        Date.now(),
        data,
        JSON.stringify(specific),
        a.id,
      ),
    ]);
    return c.json(
      prefs(
        await one(
          c.env,
          "SELECT * FROM client_settings WHERE user_id=? AND kind=?",
          a.id,
          a.kind,
        ),
      ),
    );
  });
  app.get("/api/v2/me/settings/:kind", async (c) => {
    const a = actor(c),
      k = c.req.param("kind");
    if (a.kind && k !== a.kind) fail(403, "wrong_device");
    const r = await one(
      c.env,
      "SELECT kind,schema_version,revision,source_kind,source_revision,updated_at,fields FROM client_settings WHERE user_id=? AND kind=?",
      a.id,
      k,
    );
    if (!r) fail(404, "not_found");
    c.header("ETag", '"' + r.revision + '"');
    if (!a.kind) {
      delete r.fields;
      return c.json(r);
    }
    return c.json(prefs(r));
  });
  app.patch("/api/v2/me/settings/:kind", async (c) => {
    const a = device(c);
    if (c.req.param("kind") !== a.kind) fail(403, "wrong_device");
    const hdr = c.req.header("If-Match") || "";
    if (!/^"\d+"$/.test(hdr)) fail(428, "if_match_required");
    const b = await json(c);
    const patch = safePrefs(b.fields ?? b, a.kind!);
    const r = await one(
      c.env,
      "UPDATE client_settings SET fields=json_patch(fields,?),revision=revision+1,updated_at=? WHERE user_id=? AND kind=? AND revision=? RETURNING kind,schema_version,revision,updated_at,fields",
      JSON.stringify(patch),
      Date.now(),
      a.id,
      a.kind,
      Number(hdr.slice(1, -1)),
    );
    if (!r) fail(412, "precondition");
    c.header("ETag", '"' + r.revision + '"');
    return c.json(prefs(r));
  });
  app.post("/api/v2/pair-tickets", async (c) => {
    const a = device(c, ["android_tv"]);
    const code = token().slice(0, 12).toUpperCase(),
      until = Date.now() + 120000;
    await c.env.DB.batch([
      sql(
        c.env,
        "DELETE FROM pair_tickets WHERE tv_id=? OR expires_at<=?",
        a.device_id,
        Date.now(),
      ),
      sql(
        c.env,
        "INSERT INTO pair_tickets(digest,tv_id,expires_at) VALUES(?,?,?)",
        await digest(code),
        a.device_id,
        until,
      ),
    ]);
    return c.json({ code, expiresAt: until });
  });
  app.post("/api/v2/pairs", async (c) => {
    const a = device(c, mobilenew),
      b = await json(c);
    const h = await digest(textField(b.code, 12).toUpperCase()),
      pid = id();
    const rs = await c.env.DB.batch([
      sql(
        c.env,
        `UPDATE pair_tickets SET claimed_id=? WHERE digest=? AND claimed_id IS NULL AND expires_at>? AND EXISTS(SELECT 1 FROM devices d WHERE d.id=tv_id AND d.user_id=? AND d.revoked=0)`,
        a.device_id,
        h,
        Date.now(),
        a.id,
      ),
      sql(
        c.env,
        `INSERT INTO pairs(id,mobile_id,tv_id,status) SELECT ?,?,tv_id,'pending' FROM pair_tickets WHERE digest=? AND claimed_id=? AND expires_at>? ON CONFLICT(mobile_id,tv_id) DO NOTHING`,
        pid,
        a.device_id,
        h,
        a.device_id,
        Date.now(),
      ),
    ]);
    if (!rs[0].meta.changes) fail(409, "ticket_unavailable");
    const p = await one(
      c.env,
      "SELECT p.id,p.status FROM pairs p JOIN pair_tickets t ON t.tv_id=p.tv_id WHERE t.digest=? AND p.mobile_id=?",
      h,
      a.device_id,
    );
    return c.json(p);
  });
  app.get("/api/v2/pairs", async (c) => {
    const a = device(c);
    return c.json(
      await rows(
        c.env,
        `SELECT p.id,p.status,p.mobile_id,p.tv_id FROM pairs p WHERE (p.mobile_id=? OR p.tv_id=?) AND (p.status='active' OR EXISTS(SELECT 1 FROM pair_tickets t WHERE t.tv_id=p.tv_id AND t.claimed_id=p.mobile_id AND t.expires_at>?))`,
        a.device_id,
        a.device_id,
        Date.now(),
      ),
    );
  });
  app.post("/api/v2/pairs/:id/confirm", async (c) => {
    const a = device(c, ["android_tv"]),
      b = await json(c);
    if (typeof b.accept !== "boolean") fail(400, "invalid");
    const pid = c.req.param("id");
    const result = await c.env.DB.batch([
      sql(
        c.env,
        `UPDATE pairs SET status=? WHERE id=? AND tv_id=? AND status='pending' AND EXISTS(SELECT 1 FROM pair_tickets t WHERE t.tv_id=pairs.tv_id AND t.claimed_id=pairs.mobile_id AND t.expires_at>?)`,
        b.accept ? "active" : "rejected",
        pid,
        a.device_id,
        Date.now(),
      ),
      sql(
        c.env,
        "DELETE FROM pair_tickets WHERE tv_id=? AND claimed_id=(SELECT mobile_id FROM pairs WHERE id=? AND tv_id=? AND status IN('active','rejected'))",
        a.device_id,
        pid,
        a.device_id,
      ),
      sql(
        c.env,
        "DELETE FROM pairs WHERE id=? AND tv_id=? AND status='rejected'",
        pid,
        a.device_id,
      ),
    ]);
    if (!result[0].meta.changes) fail(409, "expired_or_missing");
    return c.json({ accepted: b.accept });
  });
  app.delete("/api/v2/pairs/:id", async (c) => {
    const a = device(c),
      r = await sql(
        c.env,
        "DELETE FROM pairs WHERE id=? AND (tv_id=? OR mobile_id=?)",
        c.req.param("id"),
        a.device_id,
        a.device_id,
      ).run();
    if (!r.meta.changes) fail(404, "not_found");
    return c.json({ ok: true });
  });
  app.post("/api/v2/pushes", async (c) => {
    const a = device(c, mobilenew),
      b = await json(c);
    const isPage = Object.hasOwn(b, "page");
    const allowed = isPage ? ["messageId", "targetDeviceId", "page"] : [
      "messageId",
      "targetDeviceId",
      "publishedRevision",
      "lineId",
      "vodId",
      "groupId",
      "episodeId",
      "positionMs",
    ];
    if (
      Object.keys(b).length !== allowed.length ||
      Object.keys(b).some((k) => !allowed.includes(k))
    )
      fail(400, "invalid_push");
    const msg = ident(b.messageId),
      tv = ident(b.targetDeviceId);
    if (isPage && !/^[A-Za-z0-9_-]{1,128}$/.test(msg)) fail(400, "invalid_identifier");
    const payload = isPage ? { page: checkedPage(b.page) } : {
      lineId: ident(b.lineId),
      vodId: ident(b.vodId),
      groupId: ident(b.groupId),
      episodeId: ident(b.episodeId),
      positionMs: revision(b.positionMs),
      publishedRevision: revision(b.publishedRevision),
    };
    const p = await one(
      c.env,
      `SELECT p.id,d.user_id AS owner FROM pairs p JOIN devices d ON d.id=p.tv_id JOIN users u ON u.id=d.user_id
       WHERE p.mobile_id=? AND p.tv_id=? AND p.status='active' AND d.revoked=0 AND u.role='vip' AND u.enabled=1`,
      a.device_id,
      tv,
    );
    // LAN grants allow cross-account pages, never legacy direct playback.
    if (!p || (!isPage && p.owner !== a.id)) fail(403, "unpaired");
    if (isPage && !await one(c.env, "SELECT 1 FROM lan_pairs WHERE pair_id=?", p.id))
      fail(403, "lan_pair_required");
    const now = Date.now();
    await sql(
      c.env,
      `INSERT INTO pushes(id,pair_id,status,payload,created_at,expires_at)
       SELECT ?,p.id,'queued',?,?,? FROM pairs p
       WHERE p.id=? AND p.status='active'
       AND (SELECT COUNT(*) FROM pushes WHERE pair_id=p.id AND expires_at>? AND status IN('queued','claimed'))<20
       ON CONFLICT(id) DO NOTHING`,
      msg,
      JSON.stringify(payload),
      now,
      now + (isPage ? 86400000 : 300000),
      p.id,
      now,
    ).run();
    const result = await one(
      c.env,
      "SELECT status,payload FROM pushes WHERE id=? AND pair_id=?",
      msg,
      p.id,
    );
    if (!result) fail(409, "capacity_or_conflict");
    if (result.payload && result.payload !== JSON.stringify(payload))
      fail(409, "message_id_reused");
    return c.json({ messageId: msg, status: result.status });
  });
  app.post("/api/v2/pushes/claim", async (c) => {
    const a = device(c, ["android_tv"]),
      lease = token(),
      n = Date.now();
    await expire(c.env.DB, n);
    const r = await one(
      c.env,
      `UPDATE pushes SET status='claimed',lease_hash=?,lease_until=? WHERE id=(
        SELECT m.id FROM pushes m JOIN pairs p ON p.id=m.pair_id
        WHERE p.tv_id=? AND p.status='active' AND m.expires_at>?
        AND (m.status='queued' OR(m.status='claimed' AND m.lease_until<=?))
        ORDER BY json_type(m.payload,'$.page') IS NOT NULL DESC,m.created_at,m.id LIMIT 1
       ) RETURNING id,payload,expires_at`,
      await digest(lease),
      n + 30000,
      a.device_id,
      n,
      n,
    );
    return c.json({
      message: r
        ? {
            messageId: r.id,
            ...JSON.parse(r.payload),
            expiresAt: r.expires_at,
            lease,
          }
        : null,
    });
  });
  for (const action of ["ack", "release", "renew"])
    app.post("/api/v2/pushes/:id/" + action, async (c) => {
      const a = device(c, ["android_tv"]),
        b = await json(c),
        lease = await digest(textField(b.lease, 64)),
        n = Date.now();
      const status =
        action === "ack"
          ? b.status
          : action === "release"
            ? "queued"
            : "claimed";
      if (
        !["played", "opened", "rejected", "failed", "queued", "claimed"].includes(
          status,
        ) ||
        (action === "ack" && !["played", "opened", "rejected", "failed"].includes(status))
      )
        fail(400, "invalid_status");
      const terminal = action === "ack";
      const r = await sql(
        c.env,
        `UPDATE pushes SET status=?,lease_hash=?,lease_until=?,payload=CASE WHEN ? THEN NULL ELSE payload END,finished_at=? WHERE id=? AND pair_id IN(SELECT id FROM pairs WHERE tv_id=? AND status='active') AND status='claimed' AND lease_hash=? AND lease_until>? AND expires_at>?`,
        status,
        action === "renew" ? lease : null,
        action === "renew" ? n + 30000 : null,
        +terminal,
        terminal ? n : null,
        c.req.param("id"),
        a.device_id,
        lease,
        n,
        n,
      ).run();
      if (!r.meta.changes) fail(409, "stale_lease");
      return c.json({ status });
    });
  app.get("/api/v2/pushes/:id", async (c) => {
    const a = device(c);
    await expire(c.env.DB, Date.now());
    const r = await one(
      c.env,
      "SELECT m.id,m.status,m.finished_at FROM pushes m JOIN pairs p ON p.id=m.pair_id WHERE m.id=? AND(p.mobile_id=? OR p.tv_id=?)",
      c.req.param("id"),
      a.device_id,
      a.device_id,
    );
    if (!r) fail(404, "not_found");
    return c.json(r);
  });
}
export async function expire(db: D1Database, t: number) {
  await db.batch([
    db
      .prepare(
        "UPDATE pushes SET status='expired',payload=NULL,lease_hash=NULL,lease_until=NULL,finished_at=? WHERE status IN('queued','claimed') AND expires_at<=?",
      )
      .bind(t, t),
    db.prepare("DELETE FROM pushes WHERE finished_at<?").bind(t - 86400000),
    db.prepare("DELETE FROM pair_tickets WHERE expires_at<=?").bind(t),
    db.prepare("DELETE FROM drive_qr_sessions WHERE expires_at<=?").bind(t),
    db.prepare("DELETE FROM sessions WHERE refresh_until<=?").bind(t),
    db
      .prepare("DELETE FROM auth_attempts WHERE bucket<?")
      .bind(Math.floor(t / 60000) - 5),
  ]);
}
