import type { Hono } from "hono";
import {
  type AppEnv, type Environ, actor, admin, audit, fail, id, json, one, rows, sql,
} from "./common";
import { dirtyAll, compensate } from "./publishing";

// Keep the move and the original guarded DELETE in the same D1 batch. The
// recycle_relations trigger copies flags and tags before their FK cascade.
export function archiveLines(e: Environ, where: string, ...args: string[]) {
  return sql(e, `INSERT INTO recycled_lines
    (id,kind,feed_id,feed_name,identity,name,payload,enabled,ordinal,priority_override,remark,removed_at)
    SELECT id,kind,feed_id,COALESCE((SELECT name FROM feeds WHERE id=l.feed_id),''),
      identity,name,payload,enabled,ordinal,priority_override,remark,?
    FROM lines l WHERE ${where}`, Date.now(), ...args);
}

export function recycleRoutes(app: Hono<AppEnv>, validateCustom: (payload: unknown) => void) {
  const base = "/api/v2/admin/recycle-bin";
  app.get(base, async c => {
    admin(c);
    const result = await rows(c.env, `SELECT r.id,r.kind,r.name,r.enabled,
        COALESCE(r.priority_override,r.ordinal) ordinal,r.remark,r.removed_at removedAt,
        r.feed_name feedName, f.id IS NOT NULL feedAvailable,
        json_type(r.payload,'$.url')='text' AND json_type(r.payload,'$.api') IS NULL live,
        (SELECT json_group_array(t.name ORDER BY t.name) FROM recycled_tags rt
          JOIN tags t ON t.id=rt.tag_id WHERE rt.line_id=r.id) tags
      FROM recycled_lines r LEFT JOIN feeds f ON f.id=r.feed_id
      ORDER BY r.removed_at DESC,r.id`);
    return c.json({ items:result.map(r => ({
      ...r, live:!!r.live, enabled:!!r.enabled, feedAvailable:!!r.feedAvailable, tags:JSON.parse(r.tags),
    })) });
  });

  app.post(base+"/:id/restore", async c => {
    admin(c);
    const uid=c.req.param("id")!, b=await json(c);
    if (Object.keys(b).some(k=>k!=="asCustom") ||
        (b.asCustom!==undefined && typeof b.asCustom!=="boolean")) fail(400,"invalid");
    const row=await one(c.env,"SELECT * FROM recycled_lines WHERE id=?",uid);
    if (!row) fail(404,"not_found");
    const version=c.req.query("removedAt");
    if (version!==undefined && version!==String(row.removed_at)) fail(409,"catalog_changed");
    const convert=!!b.asCustom && row.kind==="subscription_lines";
    if (convert) validateCustom(JSON.parse(row.payload));
    const kind=convert?"custom_lines":row.kind;
    const feed=convert?null:row.feed_id;
    // Guard the item and its live destination inside the write transaction.
    // The guard aborts the entire batch on a concurrent return, purge or source deletion.
    await c.env.DB.batch([
      sql(c.env,`INSERT INTO catalog_mutation_guards(token,ok) SELECT ?,0
        WHERE NOT EXISTS(SELECT 1 FROM recycled_lines WHERE id=? AND removed_at=?)
          OR (? IS NOT NULL AND NOT EXISTS(SELECT 1 FROM feeds WHERE id=?))
          OR EXISTS(SELECT 1 FROM lines WHERE id=? OR (feed_id=? AND identity=?))`,
        id(),uid,row.removed_at,feed,feed,uid,feed,row.identity),
      sql(c.env,`INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal,priority_override,remark)
        SELECT id,?,?,?,name,payload,enabled,?,?,remark FROM recycled_lines WHERE id=?`,
        kind,feed,convert?uid:row.identity,convert?(row.priority_override??row.ordinal):row.ordinal,
        convert?null:row.priority_override,uid),
      // restore_relations restores saved choices first. New members need current defaults.
      sql(c.env,`INSERT OR IGNORE INTO line_flags(user_id,line_id,enabled)
        SELECT user_id,?,? FROM category_defaults WHERE category=? AND follow=0`,uid,row.enabled,kind),
      ...dirtyAll(c.env),
      audit(c.env,actor(c).id,convert?"restore_as_custom":"restore_line",uid),
    ]);
    c.executionCtx.waitUntil(compensate(c.env));
    return c.json({id:uid,kind});
  });

  app.delete(base+"/:id", async c => {
    admin(c);
    const uid=c.req.param("id")!;
    // The same ID can return and be recycled again while a confirmation is open.
    const version=c.req.query("removedAt")??null;
    await c.env.DB.batch([
      sql(c.env,`INSERT INTO catalog_mutation_guards(token,ok) SELECT ?,0
        WHERE NOT EXISTS(SELECT 1 FROM recycled_lines WHERE id=? AND (? IS NULL OR CAST(removed_at AS TEXT)=?))`,
        id(),uid,version,version),
      sql(c.env,"DELETE FROM recycled_lines WHERE id=?",uid),
      audit(c.env,actor(c).id,"purge_line",uid),
    ]);
    return c.json({ok:true});
  });
}
