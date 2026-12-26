import { archiveLines, recycleRoutes } from "./recycle-bin";
import { Hono } from "hono";
import {
  type AppEnv,
  actor,
  admin,
  one,
  rows,
  sql,
  fail,
  flag,
  json,
  textField,
  revision,
  id,
  token,
  digest,
  audit,
} from "./common";
import {
  categories,
  scopeItems,
  effective,
  summary,
  normalizeSite,
} from "./domain.mjs";
import {
  catalog,
  activeTarget,
  dirtyAll,
  dirtyMember,
  publish,
  readConfig,
  compensate,
} from "./publishing";
import { publishable } from "./feeds";
import { normalizeLive, isLivePayload } from "./live.mjs";

export function livePayload(value: unknown) {
  if (!publishable(value)) fail(400, "invalid_live");
  try {
    const source = normalizeLive(value);
    if (publishable(source)) return source;
  } catch { /* invalid field or URL */ }
  return fail(400, "invalid_live");
}
export function sitePayload(site: unknown) {
  let payload: { name: string; type: number; api: string; jar?: string };
  try {
    payload = normalizeSite(site, "https://invalid.invalid/");
  } catch {
    return fail(400, "invalid_site");
  }
  if (![0, 1, 3, 4].includes(payload.type) ||
      (!/^https?:\/\//i.test(payload.api) &&
       !(payload.type === 3 && /^csp_[a-zA-Z0-9_]+$/.test(payload.api) &&
         typeof payload.jar === "string" && /^https?:\/\//i.test(payload.jar))) ||
      /[?#@]/.test(payload.api) || !publishable(site) || !publishable(payload))
    return fail(400, "unpublishable_site");
  return payload;
}

export function checkSiteMetadata(metadata: Record<string, unknown>) {
  const valid = [
    "legacyKey",
    "remark",
    "isHomeSearch",
    "isDefault",
    "legacyProxy",
  ];
  if (!Object.keys(metadata).every((k) => valid.includes(k)))
    fail(400, "invalid_site_metadata");
  for (const [k, max] of [
    ["legacyKey", 128],
    ["remark", 400],
  ] as const)
    if (
      metadata[k] !== undefined &&
      (typeof metadata[k] !== "string" || metadata[k].length > max)
    )
      fail(400, "invalid_site_metadata");
  for (const k of ["isHomeSearch", "isDefault"])
    if (metadata[k] !== undefined && typeof metadata[k] !== "boolean")
      fail(400, "invalid_site_metadata");
  if (
    metadata.legacyProxy !== undefined &&
    metadata.legacyProxy !== "off" && metadata.legacyProxy !== "not_carried"
  )
    fail(400, "unsupported_proxy");
}

function selectedIds(x: unknown): x is string[] {
  return Array.isArray(x) && x.length >= 1 && x.length <= 1000 &&
    new Set(x).size === x.length &&
    x.every(v => typeof v === "string" && v.length >= 1 && v.length <= 128);
}
const missingItems = `EXISTS(SELECT 1 FROM json_each(?) AS x
  WHERE NOT EXISTS (SELECT 1 FROM feeds WHERE json_extract(x.value,'$.category')='feeds' AND id=json_extract(x.value,'$.itemId'))
    AND NOT EXISTS (SELECT 1 FROM lines WHERE kind=json_extract(x.value,'$.category') AND id=json_extract(x.value,'$.itemId')))`;

export function subscriptions(app: Hono<AppEnv>) {
  recycleRoutes(app, payload => {
    if (isLivePayload(payload)) livePayload(payload);
    else sitePayload(payload);
  });
  app.get("/api/v2/catalog", async (c) => {
    const a = actor(c),
      g = await catalog(c.env, a.id),
      eff = new Set(effective(g.items, g.flags).map((i: any) => i.id));
    const tagRows = await rows(
        c.env,
        "SELECT lt.line_id,t.name,t.id FROM line_tags lt JOIN tags t ON t.id=lt.tag_id UNION ALL SELECT ft.feed_id,t.name,t.id FROM feed_tags ft JOIN tags t ON t.id=ft.tag_id ORDER BY name",
      ),
      marks = new Map<string, string[]>();
    for (const r of tagRows) {
      const list = marks.get(r.line_id) ?? [];
      list.push(r.name);
      marks.set(r.line_id, list);
    }
    return c.json({
      modeRevision: a.mode_revision,
      ...summary(g.items, g.flags, g.defaults),
      items: g.items.map((i) => ({
        id: i.id,
        name: i.name,
        category: i.kind,
        ...(i.payload && isLivePayload(JSON.parse(i.payload)) ? { live: true } : {}),
        feedId: i.feedId,
        tags: marks.get(i.id) ?? [],
        ...(a.role === "admin" ? {priority:i.ordinal,remark:i.remark} : {}),
        following: !g.flags.has(i.id),
        enabled: g.flags.has(i.id) ? g.flags.get(i.id) : !!i.enabled,
        effective:
          i.kind === "feeds"
            ? (g.flags.get(i.id) ?? !!i.enabled)
            : eff.has(i.id),
      })),
    });
  });
  async function change(c: any, selection: boolean) {
    const a = actor(c);
    if (a.role !== "vip") fail(403, "forbidden");
    const b = await json(c),
      rev = revision(b.modeRevision);
    if (a.mode_revision !== rev) fail(409, "conflict");
    const g = await catalog(c.env, a.id),
      statements: D1PreparedStatement[] = [];
    const unchanged = async () => {
      const latest = await one(
        c.env,
        "SELECT mode_revision FROM users WHERE id=? AND enabled=1 AND role='vip'",
        a.id,
      );
      if (latest?.mode_revision !== rev) fail(409, "conflict");
      return c.json({ modeRevision: rev, unchanged: true });
    };
    const guard =
      "EXISTS(SELECT 1 FROM users WHERE id=? AND mode_revision=? AND role='vip')";
    if (!selection) {
      let list;
      try {
        list = scopeItems(g.items, b);
      } catch {
        fail(400, "invalid_scope");
      }
      const follow = flag(b.follow);
      const affected = list as any[];
      const matching = affected.every((i) => !g.flags.has(i.id) === !!follow);
      const cats =
        b.scope === "global"
          ? categories
          : b.scope === "category"
            ? [b.category]
            : [];
      if (
        matching &&
        cats.every((k: string) => (g.defaults[k] ?? true) === !!follow)
      )
        return unchanged();
      for (const k of cats)
        statements.push(
          sql(
            c.env,
            "INSERT INTO category_defaults SELECT ?,?,? WHERE " +
              guard +
              " ON CONFLICT(user_id,category) DO UPDATE SET follow=excluded.follow",
            a.id,
            k,
            flag(b.follow),
            a.id,
            rev,
          ),
        );
      for (const kind of categories) {
        if (b.scope !== "global" && kind !== b.category) continue;
        const isFeed = kind === "feeds",
          tbl = isFeed ? "feed_flags" : "line_flags",
          fk = isFeed ? "feed_id" : "line_id",
          src = isFeed ? "feeds" : "lines";
        const cond =
          (isFeed ? "1=1" : "kind=?") + (b.scope === "item" ? " AND id=?" : "");
        const vals = [
          ...(isFeed ? [] : [kind]),
          ...(b.scope === "item" ? [b.itemId] : []),
        ];
        statements.push(
          b.follow
            ? sql(
                c.env,
                "DELETE FROM " +
                  tbl +
                  " WHERE user_id=? AND " +
                  fk +
                  " IN(SELECT id FROM " +
                  src +
                  " WHERE " +
                  cond +
                  ") AND " +
                  guard,
                a.id,
                ...vals,
                a.id,
                rev,
              )
            : sql(
                c.env,
                "INSERT OR IGNORE INTO " +
                  tbl +
                  " SELECT ?,id,enabled FROM " +
                  src +
                  " WHERE " +
                  cond +
                  " AND " +
                  guard,
                a.id,
                ...vals,
                a.id,
                rev,
              ),
        );
      }
    } else {
      if (!Array.isArray(b.items) || !b.items.length || b.items.length > 1000)
        fail(400, "invalid_selection");
      const ids = new Set();
      const prepared = b.items.map((x: any) => {
        const i = g.items.find(
          (v) => v.id === x?.itemId && v.kind === x?.category,
        );
        if (!i || !g.flags.has(i.id) || ids.has(i.id))
          fail(409, "not_independent");
        ids.add(i.id);
        return { ...x, enabled: flag(x.enabled) };
      });
      if (prepared.every((x: any) => g.flags.get(x.itemId) === !!x.enabled))
        return unchanged();
      for (const kind of ["feeds", "lines"]) {
        const arr = prepared.filter(
          (i: any) => (i.category === "feeds") === (kind === "feeds"),
        );
        if (!arr.length) continue;
        const table = kind === "feeds" ? "feed_flags" : "line_flags",
          fk = kind === "feeds" ? "feed_id" : "line_id";
        const values = JSON.stringify(
          Object.fromEntries(arr.map((i: any) => [i.itemId, i.enabled])),
        );
        statements.push(
          sql(
            c.env,
            "UPDATE " +
              table +
              " SET enabled=(SELECT value FROM json_each(?) WHERE key=" +
              fk +
              ") WHERE user_id=? AND " +
              fk +
              " IN(SELECT key FROM json_each(?)) AND " +
              guard,
            values,
            a.id,
            values,
            a.id,
            rev,
          ),
        );
      }
    }
    statements.push(
      sql(
        c.env,
        "UPDATE users SET mode_revision=mode_revision+1 WHERE id=? AND mode_revision=?",
        a.id,
        rev,
      ),
    );
    const marker = statements.length;
    const op = id();
    const requested = selection
      ? JSON.stringify(
          b.items.map((x: any) => ({ id: x.itemId, kind: x.category })),
        )
      : "[]";
    const precondition = sql(
      c.env,
      `INSERT INTO mutation_guards(token,ok) SELECT ?,CASE WHEN EXISTS(SELECT 1 FROM users WHERE id=? AND enabled=1 AND role='vip' AND mode_revision=?) AND NOT EXISTS(SELECT 1 FROM json_each(?) x WHERE NOT EXISTS(SELECT 1 FROM feed_flags f WHERE json_extract(x.value,'$.kind')='feeds' AND f.user_id=? AND f.feed_id=json_extract(x.value,'$.id')) AND NOT EXISTS(SELECT 1 FROM line_flags f JOIN lines l ON l.id=f.line_id WHERE l.kind=json_extract(x.value,'$.kind') AND f.user_id=? AND f.line_id=json_extract(x.value,'$.id'))) THEN 1 ELSE 0 END`,
      op,
      a.id,
      rev,
      requested,
      a.id,
      a.id,
    );
    // Only the winning revision may enqueue, and only when selection writes actually committed.
    const result = await c.env.DB.batch([
      precondition,
      ...statements,
      ...dirtyMember(c.env, a.id, rev + 1),
      sql(c.env, "DELETE FROM mutation_guards WHERE token=?", op),
    ]);
    if (!result[marker].meta.changes) fail(409, "conflict");
    c.executionCtx.waitUntil(compensate(c.env));
    return c.json({ modeRevision: rev + 1 });
  }
  app.put("/api/v2/me/follow", (c) => change(c, false));
  app.patch("/api/v2/me/selections", (c) => change(c, true));
  app.patch("/api/v2/me/follow/batch", async (c) => {
    const a = actor(c);
    if (a.role !== "vip") fail(403, "forbidden");
    const b = await json(c);
    const rev = revision(b.modeRevision);
    const follow = flag(b.follow);
    if (follow && b.enabled !== undefined) fail(400, "invalid_selection");
    const v = b.enabled === undefined ? null : flag(b.enabled);
    if (!Array.isArray(b.items) || !selectedIds(b.items.map((x:any) => x?.itemId)) ||
        !b.items.every((x:any) => categories.includes(x?.category)))
      fail(400, "invalid_selection");
    if (rev !== a.mode_revision) fail(409, "conflict");
    const op = id();
    const clauses = [];
    for (const feed of [true, false]) {
      const wanted = b.items.filter((i:any) => (i.category === "feeds") === feed);
      if (!wanted.length) continue;
      const ids = JSON.stringify(wanted.map((i:any) => i.itemId));
      const tbl = feed ? "feed_flags" : "line_flags";
      const key = feed ? "feed_id" : "line_id";
      const src = feed ? "feeds" : "lines";
      clauses.push(follow
        ? sql(c.env, `DELETE FROM ${tbl} WHERE user_id=? AND ${key} IN (SELECT value FROM json_each(?))`, a.id, ids)
        : sql(c.env, `INSERT INTO ${tbl} SELECT ?,id,COALESCE(?,enabled) FROM ${src}
                       WHERE id IN (SELECT value FROM json_each(?)) ON CONFLICT DO ${v === null ? "NOTHING" : "UPDATE SET enabled=excluded.enabled"}`, a.id, v, ids));
    }
    await c.env.DB.batch([
      sql(c.env, `INSERT INTO mutation_guards(token,ok)
        SELECT ?,CASE WHEN EXISTS (SELECT 1 FROM users WHERE id=? AND enabled=1 AND role='vip' AND mode_revision=?)
          AND NOT ${missingItems} THEN 1 ELSE 0 END`,
        op, a.id, rev, JSON.stringify(b.items.map((x:any) => ({category:x.category,itemId:x.itemId})))) ,
      ...clauses,
      sql(c.env, "UPDATE users SET mode_revision=mode_revision+1 WHERE id=? AND mode_revision=?", a.id, rev),
      ...dirtyMember(c.env, a.id, rev+1),
      sql(c.env, "DELETE FROM mutation_guards WHERE token=?", op),
    ]);
    c.executionCtx.waitUntil(compensate(c.env));
    return c.json({modeRevision: rev+1});
  });
  app.patch("/api/v2/admin/catalog/batch", async (c) => {
    admin(c);
    const a = actor(c), b = await json(c);
    if (!Object.keys(b).every(k => ["category","ids","enabled","priority","remark","tags"].includes(k)))
      fail(400,"unsupported_catalog_field");
    if (!categories.includes(b.category) || !selectedIds(b.ids)) fail(400,"invalid_catalog_batch");
    const hasEnabled = b.enabled !== undefined, hasPriority = b.priority !== undefined, hasRemark = b.remark !== undefined;
    if (!(hasEnabled || hasPriority || hasRemark || b.tags !== undefined) ||
        (hasRemark && (typeof b.remark !== "string" || b.remark.length > 400)))
      fail(400,"invalid_catalog_batch");
    const enabled = hasEnabled ? flag(b.enabled) : null, priority = hasPriority ? revision(b.priority) : null;
    let tags: string[] = [];
    let action: string | undefined;
    if (b.tags !== undefined) {
      if (!b.tags || !Array.isArray(b.tags.tagIds)) fail(400,"invalid_catalog_batch");
      action = b.tags.operation;
      tags = b.tags.tagIds;
      if (!(action === "clear" ? tags.length === 0 :
          ["add","remove","replace"].includes(action || "") && selectedIds(tags) && tags.length <= 50))
        fail(400,"invalid_catalog_batch");
    }
    const feed = b.category === "feeds", src = feed ? "feeds" : "lines";
    const where = "id IN (SELECT value FROM json_each(?))" + (feed ? "" : " AND kind=?");
    const ids = JSON.stringify(b.ids), tagList = JSON.stringify(tags);
    const selection = feed ? [ids] : [ids,b.category];
    const op = id();
    const statements = [
      sql(c.env, `INSERT INTO catalog_mutation_guards(token,ok)
        SELECT ?,CASE WHEN EXISTS(SELECT 1 FROM users WHERE id=? AND enabled=1 AND role='admin')
        AND (SELECT count(*) FROM ${src} WHERE ${where})=?
        AND (SELECT count(*) FROM tags WHERE id IN(SELECT value FROM json_each(?)))=? THEN 1 ELSE 0 END`,
        op,a.id,...selection,b.ids.length,tagList,tags.length),
    ];
    const column = b.category === "subscription_lines" ? "priority_override" : "ordinal";
    if (hasEnabled || hasPriority || (hasRemark && b.category !== "sites"))
      statements.push(sql(c.env, `UPDATE ${src}
        SET enabled=COALESCE(?,enabled),${column}=COALESCE(?,${column}),remark=COALESCE(?,remark) WHERE ${where}`,
        enabled,priority,hasRemark && b.category !== "sites" ? b.remark.trim() : null,...selection));
    if (hasRemark && b.category === "sites")
      statements.push(sql(c.env, `INSERT INTO site_configs(line_id,settings)
        SELECT id,json_object('remark',?) FROM lines WHERE ${where}
        ON CONFLICT(line_id) DO UPDATE SET settings=json_set(site_configs.settings,'$.remark',json_extract(excluded.settings,'$.remark'))`,
        b.remark.trim(),...selection));
    const table = feed ? "feed_tags" : "line_tags", key = feed ? "feed_id" : "line_id";
    if (action === "remove" || action === "replace" || action === "clear")
      statements.push(sql(c.env, `DELETE FROM ${table} WHERE ${key} IN (SELECT value FROM json_each(?))` +
        (action === "remove" ? " AND tag_id IN (SELECT value FROM json_each(?))" : ""),
        ids,...(action === "remove" ? [tagList] : [])));
    if (action === "add" || action === "replace")
      statements.push(sql(c.env,`INSERT OR IGNORE INTO ${table}(${key},tag_id)
        SELECT i.value,t.value FROM json_each(?) i CROSS JOIN json_each(?) t`,ids,tagList));
    if (hasEnabled || hasPriority) statements.push(...dirtyAll(c.env));
    statements.push(audit(c.env,a.id,"edit_catalog_batch",b.category),sql(c.env,"DELETE FROM catalog_mutation_guards WHERE token=?",op));
    await c.env.DB.batch(statements);
    if (hasEnabled || hasPriority) c.executionCtx.waitUntil(compensate(c.env));
    return c.json({changed:b.ids.length});
  });
  app.get("/api/v2/me/subscription", async (c) => {
    const a = actor(c),
      t = await activeTarget(c.env, a);
    const v = await one(
      c.env,
      "SELECT revision,published,due_at,min_valid FROM targets WHERE id=?",
      t,
    );
    const tok = await one(
      c.env,
      "SELECT user_id FROM feed_tokens WHERE user_id=?",
      a.id,
    );
    return c.json({
      target: t === "default" ? "default" : "personal",
      revision: v?.revision ?? 0,
      publishedRevision: v?.published ?? 0,
      dueAt: v?.due_at ?? 0,
      hasLink: !!tok,
    });
  });
  app.post("/api/v2/me/subscription/rotate", async (c) => {
    const a = actor(c),
      s = token();
    await sql(
      c.env,
      "INSERT INTO feed_tokens VALUES(?,?) ON CONFLICT(user_id) DO UPDATE SET token_hash=excluded.token_hash",
      a.id,
      await digest(s),
    ).run();
    return c.json({ url: new URL("/s/" + s + "/tvbox.json", c.req.url).href });
  });
  app.post("/api/v2/me/subscription/generate", async (c) => {
    const t = await activeTarget(c.env, actor(c));
    await sql(
      c.env,
      "INSERT OR IGNORE INTO targets(id,revision) VALUES(?,1)",
      t,
    ).run();
    await publish(c.env, t, true);
    return c.json({
      target: t === "default" ? "default" : "personal",
      ...(await one(
        c.env,
        "SELECT revision,published FROM targets WHERE id=?",
        t,
      )),
    });
  });
  app.get("/api/v2/me/subscription/config", (c) => readConfig(c, actor(c)));
  app.get("/s/:token/tvbox.json", async (c) => {
    const t = c.req.param("token");
    if (!/^[0-9a-f]{64}$/.test(t)) fail(401, "unauthenticated");
    const u = await one(
      c.env,
      "SELECT u.id,u.role FROM feed_tokens f JOIN users u ON f.user_id=u.id WHERE f.token_hash=? AND u.enabled=1",
      await digest(t),
    );
    if (!u) fail(401, "unauthenticated");
    return readConfig(c, u);
  });
  app.patch("/api/v2/admin/defaults", async (c) => {
    admin(c);
    const b = await json(c);
    if (!Array.isArray(b.items) || !b.items.length || b.items.length > 1000)
      fail(400, "invalid");
    const g = await catalog(c.env, ""),
      map = new Map(g.items.map((i) => [i.id, i]));
    const touched = new Set(),
      batch = [];
    for (const item of b.items) {
      const i = map.get(item?.itemId);
      if (!i || i.kind !== item.category || touched.has(i.id))
        fail(400, "invalid_item");
      touched.add(i.id);
      const v = flag(item.enabled);
      if (Number(i.enabled) !== v)
        batch.push(
          sql(
            c.env,
            "UPDATE " +
              (i.kind === "feeds" ? "feeds" : "lines") +
              " SET enabled=? WHERE id=?",
            v,
            i.id,
          ),
        );
    }
    if (batch.length) {
      await c.env.DB.batch([...batch, ...dirtyAll(c.env)]);
      c.executionCtx.waitUntil(compensate(c.env));
    }
    return c.json({ changed: batch.length });
  });
  app.post("/api/v2/admin/sites/import", async (c) => {
    admin(c);
    const b = await json(c);
    if (!Array.isArray(b.sites) || !b.sites.length || b.sites.length > 25 ||
        (b.dryRun !== undefined && typeof b.dryRun !== "boolean"))
      fail(400, "invalid_site_import");
    const dryRun = b.dryRun !== false;
    const buildKey = (p: ReturnType<typeof sitePayload>) =>
      JSON.stringify([p.type, p.api, p.jar || ""]);
    const keys = new Set((await rows(c.env,
      "SELECT payload FROM lines WHERE kind='sites'")).map((l) => buildKey(JSON.parse(l.payload))));
    const result: { row: number; status: string; name?: string; reason?: string }[] = [];
    const statements: D1PreparedStatement[] = [];
    const inserts: { row: number; stmt: number }[] = [];
    for (const [i, raw] of b.sites.entries()) {
      const r = { row: i + 1, status: "invalid" } as (typeof result)[number];
      result.push(r);
      let p;
      try { p = sitePayload(raw); } catch { r.reason = "invalid_or_unpublishable_site"; continue; }
      r.name = p.name;
      const key = buildKey(p);
      if (keys.has(key)) { r.status = "duplicate"; continue; }
      r.status = "ready";
      keys.add(key);
      if (dryRun) continue;
      const uid = id();
      inserts.push({ row: i, stmt: statements.length });
      statements.push(
        sql(c.env,
          `INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal)
           SELECT ?,'sites',?,?,?,1,0 WHERE NOT EXISTS (
            SELECT 1 FROM lines WHERE kind='sites' AND json_extract(payload,'$.type')=?
             AND json_extract(payload,'$.api')=? AND COALESCE(json_extract(payload,'$.jar'),'')=?)`,
          uid, uid, p.name, JSON.stringify(p), p.type, p.api, p.jar || ""),
        sql(c.env,
          `INSERT INTO line_flags SELECT d.user_id,l.id,l.enabled FROM category_defaults d
           JOIN lines l ON l.id=? WHERE d.category='sites' AND d.follow=0`, uid),
      );
    }
    let created = 0;
    if (statements.length) {
      const saved = await c.env.DB.batch([...statements, ...dirtyAll(c.env),
        audit(c.env, actor(c).id, "import_sites", "sites")]);
      for (const item of inserts) {
        const ok = (saved[item.stmt].meta.changes ?? 0) > 0;
        result[item.row].status = ok ? "created" : "duplicate";
        if (ok) created++;
      }
      c.executionCtx.waitUntil(compensate(c.env));
    }
    return c.json({ results: result, created });
  });
  app.post("/api/v2/admin/sites/delete-batch", async (c) => {
    admin(c);
    const b = await json(c);
    if (!Array.isArray(b.ids) || !b.ids.length || b.ids.length > 1000 ||
        !b.ids.every((x: unknown) => typeof x === "string" && x.length > 0 && x.length <= 128))
      fail(400, "invalid_site_selection");
    const ids = [...new Set(b.ids)];
    const selected = JSON.stringify(ids);
    if ((await one(c.env,
      "SELECT COUNT(*) AS count FROM lines WHERE kind='sites' AND id IN (SELECT value FROM json_each(?))",
      selected))?.count !== ids.length) fail(409, "catalog_changed");
    const [removed] = await c.env.DB.batch([
      sql(c.env, `DELETE FROM lines WHERE kind='sites' AND id IN (SELECT value FROM json_each(?))
        AND (SELECT COUNT(*) FROM lines WHERE kind='sites' AND id IN (SELECT value FROM json_each(?)))=?`,
        selected, selected, ids.length),
      ...dirtyAll(c.env, true),
      audit(c.env, actor(c).id, "delete_sites", "sites"),
    ]);
    if ((removed.meta.changes ?? 0) !== ids.length) fail(409, "catalog_changed");
    c.executionCtx.waitUntil(compensate(c.env));
    return c.json({ deleted: removed.meta.changes ?? 0 });
  });
  for (const [path, kind] of [
    ["sites", "sites"],
    ["custom-lines", "custom_lines"],
  ]) {
    const url = "/api/v2/admin/" + path;
    app.get(url, async (c) => {
      admin(c);
      return c.json(
        await rows(
          c.env,
          "SELECT l.id,l.name,l.payload,l.enabled,l.ordinal,s.settings FROM lines l LEFT JOIN site_configs s ON l.id=s.line_id WHERE l.kind=? ORDER BY l.ordinal,l.id",
          kind,
        ),
      );
    });
    for (const method of ["post", "patch"] as const)
      app[method](method === "post" ? url : url + "/:id", async (c) => {
        admin(c);
        const b = await json(c),
          uid = method === "post" ? id() : c.req.param("id")!;
        const live = b.live !== undefined;
        if (live && (kind !== "custom_lines" || b.site !== undefined)) fail(400, "invalid_live");
        if (method === "patch") {
          const row = await one(c.env, "SELECT payload FROM lines WHERE id=? AND kind=?", uid, kind);
          if (!row) fail(404, "not_found");
          if (live !== isLivePayload(JSON.parse(row.payload))) fail(409, "catalog_changed");
        }
        const payload = live ? livePayload(b.live) : sitePayload(b.site);
        const v = b.enabled === undefined ? 1 : flag(b.enabled),
          ord = b.ordinal === undefined ? 0 : revision(b.ordinal);
        const q =
          method === "post"
            ? sql(
                c.env,
                "INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES(?,?,?,?,?,?,?)",
                uid,
                kind,
                uid,
                payload.name,
                JSON.stringify(payload),
                v,
                ord,
              )
            : sql(
                c.env,
                "UPDATE lines SET name=?,payload=?,enabled=?,ordinal=? WHERE id=? AND kind=?",
                payload.name,
                JSON.stringify(payload),
                v,
                ord,
                uid,
                kind,
              );
        const batch = [q];
        if (kind === "sites") {
          const previous = await one(
            c.env,
            "SELECT settings FROM site_configs WHERE line_id=?",
            uid,
          );
          const metadata = {
            ...(previous ? JSON.parse(previous.settings) : {}),
            ...(b.metadata ?? {}),
          };
          checkSiteMetadata(metadata);
          if (metadata.isDefault)
            batch.push(
              sql(
                c.env,
                "UPDATE site_configs SET settings=json_set(settings,'$.isDefault',json('false')) WHERE line_id!=? AND json_extract(settings,'$.isDefault')=1",
                uid,
              ),
            );
          batch.push(
            sql(
              c.env,
              "INSERT INTO site_configs(line_id,settings) VALUES(?,?) ON CONFLICT(line_id) DO UPDATE SET settings=excluded.settings",
              uid,
              JSON.stringify(metadata),
            ),
          );
        }
        if (method === "post")
          batch.push(
            sql(
              c.env,
              "INSERT INTO line_flags SELECT user_id,?,? FROM category_defaults WHERE category=? AND follow=0",
              uid,
              v,
              kind,
            ),
          );
        await c.env.DB.batch([
          ...batch,
          ...dirtyAll(c.env),
          audit(c.env, actor(c).id, "save_line", uid),
        ]);
        c.executionCtx.waitUntil(compensate(c.env));
        return c.json({ id: uid });
      });
    app.delete(url + "/:id", async (c) => {
      admin(c);
      const uid = c.req.param("id")!;
      if (
        !(await one(
          c.env,
          "SELECT id FROM lines WHERE id=? AND kind=?",
          uid,
          kind,
        ))
      )
        fail(404, "not_found");
      const recycle = kind === "custom_lines";
      await c.env.DB.batch([
        ...(recycle ? [archiveLines(c.env,"id=? AND kind=?",uid,kind)] : []),
        sql(c.env, "DELETE FROM lines WHERE id=? AND kind=?", uid, kind),
        audit(c.env,actor(c).id,recycle?"recycle_line":"delete_site",uid),
        ...dirtyAll(c.env, true),
      ]);
      c.executionCtx.waitUntil(compensate(c.env));
      return c.json({ ok: true });
    });
  }
}
