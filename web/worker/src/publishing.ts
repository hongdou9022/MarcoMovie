import { DurableObject } from "cloudflare:workers";
import { type C, type Environ, one, rows, sql, digest, fail } from "./common";
import { isLivePayload } from "./live.mjs";
import { getObject, putObject } from "./catalog-storage";
import { effective } from "./domain.mjs";
export const adminTarget = "default";
export const personal = (id: string) => "user:" + id;
export async function activeTarget(
  e: Environ,
  a: { id: string; role: string },
) {
  if (a.role === "admin") return adminTarget;
  const r = await one(
    e,
    "SELECT EXISTS(SELECT 1 FROM feed_flags WHERE user_id=? UNION ALL SELECT 1 FROM line_flags WHERE user_id=?) private",
    a.id,
    a.id,
  );
  return r.private ? personal(a.id) : adminTarget;
}
export function dirtyAll(e: Environ, deleted = false) {
  const n = Date.now() + 10000;
  return [
    sql(e, "INSERT OR IGNORE INTO targets(id) VALUES('default')"),
    sql(
      e,
      "UPDATE targets SET revision=revision+1,due_at=?,min_valid=CASE WHEN ? THEN revision+1 ELSE min_valid END",
      n,
      +deleted,
    ),
    sql(
      e,
      "INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT id||':'||revision,'publish',id,revision,due_at FROM targets",
    ),
  ];
}
export function dirtyMember(e: Environ, u: string, rev: number) {
  const t = personal(u),
    n = Date.now() + 10000;
  return [
    sql(
      e,
      `INSERT INTO targets(id,revision,due_at) SELECT ?,1,? WHERE EXISTS(SELECT 1 FROM users WHERE id=? AND mode_revision=?) ON CONFLICT(id) DO UPDATE SET revision=revision+1,due_at=excluded.due_at`,
      t,
      n,
      u,
      rev,
    ),
    sql(
      e,
      "INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT id||':'||revision,'publish',id,revision,due_at FROM targets WHERE id=? AND EXISTS(SELECT 1 FROM users WHERE id=? AND mode_revision=?)",
      t,
      u,
      rev,
    ),
  ];
}
const allItems =
  "SELECT id,'feeds' AS kind,NULL AS feedId,name,enabled,ordinal,NULL AS payload,remark FROM feeds UNION ALL SELECT l.id,l.kind,l.feed_id,l.name,l.enabled,COALESCE(l.priority_override,l.ordinal),l.payload,COALESCE(json_extract(sc.settings,'$.remark'),l.remark) FROM lines l LEFT JOIN site_configs sc ON sc.line_id=l.id";
export async function catalog(e: Environ, uid: string) {
  const result = await e.DB.batch([
    sql(e, allItems),
    sql(
      e,
      "SELECT feed_id AS id,enabled FROM feed_flags WHERE user_id=? UNION ALL SELECT line_id AS id,enabled FROM line_flags WHERE user_id=?",
      uid,
      uid,
    ),
    sql(
      e,
      "SELECT category,follow FROM category_defaults WHERE user_id=?",
      uid,
    ),
  ]);
  return {
    items: result[0].results as any[],
    flags: new Map(
      (result[1].results as any[]).map((r) => [r.id, !!r.enabled]),
    ),
    defaults: Object.fromEntries(
      (result[2].results as any[]).map((r) => [r.category, !!r.follow]),
    ),
  };
}
export async function compensate(e: Environ) {
  const pending = await rows(
    e,
    "SELECT id,kind,entity,revision FROM outbox WHERE status='pending' ORDER BY due_at LIMIT 100",
  );
  for (const p of pending) {
    if (p.kind === "publish") {
      const stub = e.PUBLISHER.get(e.PUBLISHER.idFromName(p.entity));
      const res = await stub.fetch("https://internal.invalid/schedule", {
        method: "POST",
        body: JSON.stringify({ id: p.entity }),
      });
      if (!res.ok) throw Error("schedule_failed");
    } else
      await e.JOBS.send({ kind: "fetch", id: p.entity, revision: p.revision });
    await sql(e, "UPDATE outbox SET status='sent' WHERE id=?", p.id).run();
  }
}
async function snapshotBody(e: Environ, uid: string) {
  const c = await catalog(e, uid);
  const idx = new Map(c.items.map((i) => [i.id, i]));
  const selected = effective(c.items, c.flags).sort(
    (a: any, b: any) =>
      (idx.get(a.feedId)?.ordinal ?? 0) - (idx.get(b.feedId)?.ordinal ?? 0) ||
      a.ordinal - b.ordinal ||
      a.id.localeCompare(b.id),
  );
  const sites: Record<string, unknown>[] = [], lives: Record<string, unknown>[] = [];
  for (const item of selected) {
    const entry = { ...JSON.parse(item.payload), key: "ct_" + item.id };
    (isLivePayload(entry) ? lives : sites).push(entry);
  }
  return JSON.stringify({ sites, lives, parses: [] });
}

export async function publish(e: Environ, t: string, immediate = false) {
  const target = await one(e, "SELECT * FROM targets WHERE id=?", t);
  if (!target) return;
  if (!immediate && target.due_at > Date.now()) return;
  if (target.published === target.revision && target.published > 0) return;
  const isPersonal = t.startsWith("user:");
  const uid = isPersonal ? t.slice(5) : "";
  if (isPersonal) {
    const u = await one(e, "SELECT id,role,enabled FROM users WHERE id=?", uid);
    if (!u?.enabled || (await activeTarget(e, u)) !== t) return;
  }
  const body = await snapshotBody(e, uid);
  const hash = await digest(body),
    key =
      "snapshots/" +
      encodeURIComponent(t) +
      "/" +
      target.revision +
      "/" +
      hash +
      ".json";
  await putObject(e, key, body);
  const guards = isPersonal
    ? " AND EXISTS(SELECT 1 FROM users WHERE id=? AND role='vip' AND enabled=1) AND (EXISTS(SELECT 1 FROM feed_flags WHERE user_id=?) OR EXISTS(SELECT 1 FROM line_flags WHERE user_id=?))"
    : "";
  await e.DB.batch([
    sql(
      e,
      "INSERT OR IGNORE INTO snapshots(target_id,revision,object_key,etag,created_at) SELECT id,revision,?,?,? FROM targets WHERE id=? AND revision=?" +
        guards,
      key,
      hash,
      Date.now(),
      t,
      target.revision,
      ...(isPersonal ? [uid, uid, uid] : []),
    ),
    sql(
      e,
      "UPDATE targets SET published=revision WHERE id=? AND revision=? AND EXISTS(SELECT 1 FROM snapshots WHERE target_id=? AND revision=targets.revision)" +
        guards,
      t,
      target.revision,
      t,
      ...(isPersonal ? [uid, uid, uid] : []),
    ),
  ]);
}
export async function readConfig(c: C, u: { id: string; role: string }) {
  const t = await activeTarget(c.env, u);
  const select = async (t: string) =>
    one(
      c.env,
      "SELECT s.etag,s.revision,s.object_key,t.id AS owner,t.revision AS latest,t.min_valid FROM targets t LEFT JOIN snapshots s ON t.id=s.target_id AND t.published=s.revision AND t.published>=t.min_valid WHERE t.id=?",
      t,
    );
  let snap = await select(t);
  if (t !== adminTarget && !snap?.object_key && !snap?.min_valid)
    snap = await select(adminTarget);
  if (!snap?.object_key) fail(503, "pending");
  const h = '"' + snap.etag + '"';
  c.header("ETag", h);
  c.header("X-CloudTV-Revision", String(snap.revision));
  if (c.req.header("If-None-Match") === h) return c.body(null, 304);
  let body = await getObject(c.env, snap.object_key);
  if (body !== null && await digest(body) !== snap.etag) body = null;
  if (body === null && snap.latest === snap.revision) {
    // A legacy installation may already have detached its bucket. Recover
    // only the exact published document, never a newer or another user's view.
    const rebuilt = await snapshotBody(c.env, snap.owner === adminTarget ? "" : u.id);
    if (await digest(rebuilt) === snap.etag) {
      const current = await select(snap.owner);
      if (current?.object_key === snap.object_key && current.latest === snap.revision) {
        await putObject(c.env, snap.object_key, rebuilt);
        body = rebuilt;
      }
    }
  }
  if (body === null) fail(503, "unavailable");
  return c.body(body, 200, {
    "Content-Type": "application/json; charset=utf-8",
  });
}
export class PublishCoordinator extends DurableObject<Environ> {
  async fetch(req: Request) {
    const { id: t } = await req.json<{ id: string }>();
    const current = await one(
      this.env,
      "SELECT due_at,revision,published FROM targets WHERE id=?",
      t,
    );
    if (current && current.published < current.revision) {
      await this.ctx.storage.put("target", t);
      await this.ctx.storage.setAlarm(Math.max(Date.now(), current.due_at));
    }
    return new Response(null, { status: 204 });
  }
  async alarm() {
    const t = await this.ctx.storage.get<string>("target");
    if (!t) return;
    await publish(this.env, t);
    const r = await one(
      this.env,
      "SELECT due_at,revision,published FROM targets WHERE id=?",
      t,
    );
    if (r && r.published < r.revision && r.due_at > Date.now())
      await this.ctx.storage.setAlarm(r.due_at);
  }
}
