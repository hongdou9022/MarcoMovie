import { Hono } from "hono";
import { type AppEnv, type Environ, actor, admin, audit, digest, fail, Fault, id, json, sql } from "./common";
import { norm } from "./domain.mjs";
import { feedRules, open, seal } from "./feeds";
import { compensate, dirtyAll } from "./publishing";
import { type Catalog, checkSize, maxBackup, planImport, validateBackup } from "./backup-model";

type Row = Record<string, any>;
// These projections are the entire backup boundary. No auth, user, device,
// API credential, history, queue or publishing records enter the document.
const views = {
  tags: "SELECT id,name FROM tags",
  feeds: `SELECT id,name,url_cipher,enabled,ordinal,remark,revision,generation,
    allowlist,denylist,include_list,live_allowlist,live_denylist,live_include_list,
    (SELECT json_group_array(tag_id ORDER BY tag_id) FROM feed_tags WHERE feed_id=f.id) tagIds
    FROM feeds f`,
  lines: `SELECT l.id,l.kind,l.feed_id,l.identity,l.payload,l.enabled,l.ordinal,l.remark,
    l.priority_override,s.settings,
    (SELECT json_group_array(tag_id ORDER BY tag_id) FROM line_tags WHERE line_id=l.id) tagIds
    FROM lines l LEFT JOIN site_configs s ON s.line_id=l.id`,
};
type State = Record<keyof typeof views, Row[]>;
async function snapshot(e: Environ) {
  const [tags, feeds, lines] = await e.DB.batch<Row>(Object.values(views).map(q => sql(e, q + " ORDER BY 1")));
  const state: State = { tags: tags.results, feeds: feeds.results, lines: lines.results };
  const base = (r: Row) => ({
    id: r.id, enabled: !!r.enabled, ordinal: r.ordinal, remark: r.remark, tags: JSON.parse(r.tagIds),
  });
  const data: Catalog = {
    tags: state.tags.map(t => ({ id: t.id, name: t.name })),
    feeds: await Promise.all(state.feeds.map(async f => ({
      ...base(f), name: f.name, url: await open(e, f.url_cipher), ...feedRules({}, f),
    }))),
    lines: state.lines.map(l => ({
      ...base(l), kind: l.kind, identity: l.identity, feedId: l.feed_id,
      payload: JSON.parse(l.payload), settings: l.settings === null ? null : JSON.parse(l.settings),
      priorityOverride: l.priority_override,
    })),
  };
  return { state, data };
}

// Keep each JSON bind below the D1 row budget. No SQL is taken from a file.
function* batches(items: Row[]) {
  let rows: string[] = [], size = 0;
  for (const item of items) {
    const row = JSON.stringify(item);
    const bytes = new TextEncoder().encode(row).length + 1;
    if (bytes > 1800000) fail(413, "backup_too_large");
    if (size + bytes > 512 * 1024 && rows.length) {
      yield "[" + rows.join(",") + "]";
      size = 0;
      rows = [];
    }
    rows.push(row);
    size += bytes;
  }
  if (rows.length) yield "[" + rows.join(",") + "]";
}

// A second writer can change flags, tags or priorities between the preview
// check and our batch. Recheck the exact database snapshot inside that batch.
function guards(e: Environ, state: State) {
  const checks: D1PreparedStatement[] = [];
  for (const key of Object.keys(views) as (keyof State)[]) {
    const rows = state[key];
    const guard = "INSERT INTO catalog_mutation_guards(token,ok) SELECT ?,0 WHERE ";
    checks.push(sql(e, guard + "(SELECT count(*) FROM " + key + ") != ?", id(), rows.length));
    if (!rows.length) continue;
    const changed = Object.keys(rows[0]).map(k => `d."${k}" IS NOT json_extract(j.value,'$.${k}')`).join(" OR ");
    for (const chunk of batches(rows)) {
      checks.push(sql(e, guard + `EXISTS(SELECT 1 FROM json_each(?) j
        LEFT JOIN (${views[key]}) d ON d.id=json_extract(j.value,'$.id') WHERE ${changed})`, id(), chunk));
    }
  }
  return checks;
}

function assignTags(e: Environ, data: string, category: "feed" | "line") {
  const table = category + "_tags", key = category + "_id";
  return [
    sql(e, `DELETE FROM ${table} WHERE ${key} IN (SELECT json_extract(value,'$.id') FROM json_each(?))`, data),
    sql(e, `INSERT INTO ${table}(${key},tag_id)
      SELECT json_extract(i.value,'$.id'),t.value FROM json_each(?) i JOIN json_each(i.value,'$.tags') t`, data),
  ];
}

async function write(e: Environ, userId: string, state: State, plan: ReturnType<typeof planImport>) {
  if (!(plan.tags.length || plan.feeds.length || plan.lines.length)) return;
  const statements = guards(e, state);
  for (const chunk of batches(plan.tags.map(t => ({ ...t, normalized: norm(t.name) })))) {
    statements.push(sql(e, `INSERT INTO tags(id,name,normalized)
      SELECT value->>'$.id',value->>'$.name',value->>'$.normalized' FROM json_each(?) WHERE true
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,normalized=excluded.normalized`, chunk));
  }
  const feeds = await Promise.all(plan.feeds.map(async ({url,...row}) =>
    ({...row, cipher: await seal(e, url)})));
  for (const chunk of batches(feeds)) {
    statements.push(sql(e, `INSERT INTO feeds(id,name,url_cipher,enabled,ordinal,remark,allowlist,denylist,
        include_list,live_allowlist,live_denylist,live_include_list)
      SELECT value->>'$.id',value->>'$.name',value->>'$.cipher',value->>'$.enabled',value->>'$.ordinal',
        value->>'$.remark',value->>'$.allowlist',value->>'$.denylist',value->>'$.includeList',
        value->>'$.liveAllowlist',value->>'$.liveDenylist',value->>'$.liveIncludeList'
      FROM json_each(?) WHERE true ON CONFLICT(id) DO UPDATE SET
        name=excluded.name,url_cipher=excluded.url_cipher,enabled=excluded.enabled,ordinal=excluded.ordinal,
        remark=excluded.remark,allowlist=excluded.allowlist,denylist=excluded.denylist,
        include_list=excluded.include_list,live_allowlist=excluded.live_allowlist,
        live_denylist=excluded.live_denylist,live_include_list=excluded.live_include_list,
        revision=feeds.revision+1`, chunk),
      sql(e, `INSERT INTO feed_flags(user_id,feed_id,enabled)
        SELECT d.user_id,j.value->>'$.id',j.value->>'$.enabled' FROM category_defaults d JOIN json_each(?) j
        WHERE d.follow=0 AND d.category='feeds' AND j.value->>'$.fresh'=1`, chunk),
      ...assignTags(e, chunk, "feed"));
  }
  for (const chunk of batches(plan.lines)) {
    // A backup may restore a recycled ID only to its original logical line.
    statements.push(sql(e,`INSERT INTO catalog_mutation_guards(token,ok)
      SELECT ?,0 WHERE EXISTS(SELECT 1 FROM json_each(?) j JOIN recycled_lines r
        ON r.id=j.value->>'$.id' OR (r.feed_id=j.value->>'$.feedId' AND r.identity=j.value->>'$.identity')
        WHERE r.id!=j.value->>'$.id' OR r.kind!=j.value->>'$.kind' OR r.feed_id IS NOT j.value->>'$.feedId'
          OR r.identity!=j.value->>'$.identity')`,id(),chunk),
      sql(e, `INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal,priority_override,remark)
      SELECT value->>'$.id',value->>'$.kind',value->>'$.feedId',value->>'$.identity',
        value->>'$.payload.name',value->>'$.payload',value->>'$.enabled',value->>'$.ordinal',
        value->>'$.priorityOverride',value->>'$.remark' FROM json_each(?) WHERE true
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,payload=excluded.payload,enabled=excluded.enabled,
        ordinal=excluded.ordinal,priority_override=excluded.priority_override,remark=excluded.remark`, chunk),
      sql(e, `INSERT OR IGNORE INTO line_flags(user_id,line_id,enabled)
        SELECT d.user_id,j.value->>'$.id',j.value->>'$.enabled' FROM category_defaults d JOIN json_each(?) j
        WHERE d.follow=0 AND d.category=j.value->>'$.kind' AND j.value->>'$.fresh'=1`, chunk),
      sql(e, `DELETE FROM site_configs WHERE line_id IN
        (SELECT value->>'$.id' FROM json_each(?) WHERE value->>'$.settings' IS NULL)`, chunk),
      sql(e, `INSERT INTO site_configs(line_id,settings)
        SELECT value->>'$.id',value->>'$.settings' FROM json_each(?) WHERE value->>'$.settings' IS NOT NULL
        ON CONFLICT(line_id) DO UPDATE SET settings=excluded.settings`, chunk),
      ...assignTags(e, chunk, "line"));
  }
  // Existing per-member flags remain attached to local IDs. No upstream requests
  // or replacement of the whole catalog are needed to restore the snapshot.
  if (plan.feeds.length || plan.lines.length) statements.push(...dirtyAll(e));
  statements.push(audit(e, userId, "import_catalog", "catalog"));
  try {
    await e.DB.batch(statements);
  } catch (error) {
    if (String(error).includes("cloudtv_catalog_guard")) fail(409, "backup_changed");
    if (String(error).includes("UNIQUE constraint")) fail(409, "backup_conflict");
    throw error;
  }
}

export function backupRoutes(app: Hono<AppEnv>) {
  app.get("/api/v2/admin/backup", async c => {
    admin(c);
    const { data } = await snapshot(c.env);
    const backup = {format: "cloudtv.catalog", version: 1, exportedAt: new Date().toISOString(), ...data};
    checkSize(backup);
    return c.json(backup);
  });
  app.post("/api/v2/admin/backup/import", async c => {
    admin(c);
    const b = await json(c, maxBackup + 4096).catch(error => {
      if (error instanceof Fault && error.status === 413) fail(413, "backup_too_large");
      throw error;
    });
    if ((b.mode !== "merge" && b.mode !== "update") || !b.backup ||
        Object.keys(b).some(k => !["mode","backup","confirm"].includes(k))) fail(400, "invalid_backup");
    checkSize(b.backup);
    let incoming;
    try {
      incoming = validateBackup(b.backup);
    } catch {
      return fail(400, "invalid_backup");
    }
    const { state, data } = await snapshot(c.env);
    const user = actor(c).id;
    const token = await digest(JSON.stringify([user, b.mode, b.backup, state]));
    const applied = b.confirm !== undefined;
    if (applied && b.confirm !== token) fail(409, "backup_changed");
    const plan = planImport(data, incoming, b.mode);
    if (applied) {
      await write(c.env, user, state, plan);
      if (plan.feeds.length || plan.lines.length) c.executionCtx.waitUntil(compensate(c.env));
    }
    return c.json({ applied, token, counts: plan.counts, details: plan.details });
  });
}
