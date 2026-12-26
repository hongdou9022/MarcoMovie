import type { Hono } from "hono";
import { type AppEnv, type C, actor, digest, fail, id, json, revision, rows, sql, token } from "./common";

function deviceId(c: C, tv: boolean) {
  const a = actor(c);
  const kinds = tv ? ["android_tv"] : ["android_phone", "android_pad", "ios_phone", "ios_pad"];
  if (!a.device_id || !kinds.includes(a.kind || "")) fail(403, "wrong_device");
  return a.device_id;
}
function identifier(v: unknown) {
  if (typeof v !== "string" || !/^[a-zA-Z0-9_-]{1,128}$/.test(v)) fail(400, "invalid_identifier");
  return v;
}

export function lanPairRoutes(app: Hono<AppEnv>) {
  app.get("/api/v2/lan-pairs", async c => {
    if (actor(c).kind !== "android_tv") {
      const mobile = deviceId(c, false);
      return c.json(await rows(c.env, `SELECT p.id AS pairId, p.tv_id AS tvId
        FROM lan_pairs l JOIN pairs p ON p.id=l.pair_id JOIN devices d ON d.id=p.tv_id
        JOIN users u ON u.id=d.user_id WHERE p.mobile_id=? AND p.status='active'
        AND d.revoked=0 AND u.role='vip' AND u.enabled=1`, mobile));
    }
    const tv = deviceId(c, true);
    return c.json(await rows(c.env, `SELECT l.client_id AS clientId, p.id AS pairId, p.mobile_id AS mobileId
      FROM lan_pairs l JOIN pairs p ON p.id=l.pair_id JOIN devices d ON d.id=p.mobile_id
      JOIN users u ON u.id=d.user_id WHERE l.tv_id=? AND p.status='active'
      AND d.revoked=0 AND u.role='vip' AND u.enabled=1`, tv));
  });
  app.post("/api/v2/lan-pair-tickets", async c => {
    const tv = deviceId(c, true), client = identifier((await json(c, 1024)).clientId);
    const code = token(), now = Date.now(), expiresAt = now + 120000;
    const result = await c.env.DB.batch([
      sql(c.env, "DELETE FROM lan_pair_tickets WHERE expires_at<=? OR (tv_id=? AND client_id=?)", now, tv, client),
      sql(c.env, `INSERT INTO lan_pair_tickets(digest,tv_id,client_id,expires_at)
        SELECT ?,?,?,? WHERE (SELECT count(*) FROM lan_pair_tickets WHERE tv_id=?)<32
        AND EXISTS (SELECT 1 FROM devices WHERE id=? AND revoked=0)`, await digest(code), tv, client, expiresAt, tv, tv),
    ]);
    if (!result[1].meta.changes) fail(409, "ticket_limit");
    return c.json({ code, expiresAt, tvId: tv });
  });

  app.post("/api/v2/lan-pairs", async c => {
    const mobile = deviceId(c, false), b = await json(c, 1024), tv = identifier(b.tvId);
    if (typeof b.code !== "string" || !/^[a-f0-9]{64}$/.test(b.code)) fail(400, "invalid_ticket");
    const hash = await digest(b.code), now = Date.now();
    // Every mutation depends on the still-live grant inside one D1 transaction.
    // Rebinding a LAN identity to a different account retires its old queue.
    const grant = `SELECT t.client_id FROM lan_pair_tickets t
      JOIN devices d ON d.id=t.tv_id JOIN users u ON u.id=d.user_id
      WHERE t.digest=? AND t.tv_id=? AND t.expires_at>? AND d.revoked=0 AND u.role='vip' AND u.enabled=1`;
    const result = await c.env.DB.batch([
      sql(c.env, `DELETE FROM pairs WHERE tv_id=? AND mobile_id!=? AND id IN
        (SELECT pair_id FROM lan_pairs WHERE tv_id=? AND client_id IN (${grant}))`, tv, mobile, tv, hash, tv, now),
      sql(c.env, `INSERT INTO pairs(id,mobile_id,tv_id,status)
        SELECT ?,?,?,'active' WHERE EXISTS (${grant})
        ON CONFLICT(mobile_id,tv_id) DO UPDATE SET status='active'`, id(), mobile, tv, hash, tv, now),
      sql(c.env, `INSERT INTO lan_pairs(pair_id,tv_id,client_id)
        SELECT p.id, p.tv_id, g.client_id FROM pairs p CROSS JOIN (${grant}) g
        WHERE p.mobile_id=? AND p.tv_id=? AND p.status='active'
        ON CONFLICT(pair_id) DO UPDATE SET client_id=excluded.client_id`, hash, tv, now, mobile, tv),
      sql(c.env, "DELETE FROM lan_pair_tickets WHERE digest=? AND tv_id=?", hash, tv),
    ]);
    if (!result[2].meta.changes) fail(409, "ticket_unavailable");
    return c.json({ tvId: tv, status: "active" });
  });

  app.delete("/api/v2/lan-pairs/:clientId", async c => {
    const tv = deviceId(c, true), client = identifier(c.req.param("clientId"));
    await c.env.DB.batch([
      sql(c.env, "DELETE FROM lan_pair_tickets WHERE tv_id=? AND client_id=?", tv, client),
      sql(c.env, "DELETE FROM pairs WHERE tv_id=? AND id IN (SELECT pair_id FROM lan_pairs WHERE tv_id=? AND client_id=?)", tv, tv, client),
    ]);
    return c.json({ ok: true });
  });
}

function field(v: unknown, max: number): string {
  if (typeof v !== "string" || !v.trim() || v.length > max || /[\x00-\x1f\x7f]/.test(v))
    fail(400, "invalid_page");
  return v;
}

// Only data the TV can display or resolve in its own catalog. No headers,
// plugin configuration, login material or arbitrary remote commands.
export function checkedPage(p: any) {
  if (!p || typeof p !== "object" || Array.isArray(p)) fail(400, "invalid_page");
  const keys = (...allowed: string[]) => {
    if (Object.keys(p).some(k => k !== "kind" && !allowed.includes(k))) fail(400, "invalid_page");
  };
  if (p.kind === "vod") {
    keys("lineId", "vodId", "title", "groupId", "episodeId", "positionMs");
    const pos = revision(p.positionMs ?? 0);
    if (pos > 2147483647 || (p.groupId === undefined) !== (p.episodeId === undefined)) fail(400, "invalid_page");
    return { kind: "vod", lineId: identifier(p.lineId), vodId: field(p.vodId, 512), title: field(p.title, 200),
      groupId: p.groupId === undefined ? undefined : field(p.groupId, 200),
      episodeId: p.episodeId === undefined ? undefined : field(p.episodeId, 200), positionMs: pos };
  }
  fail(400, "invalid_page");
}
