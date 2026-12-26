import { Hono } from "hono";
import { getObject, putObject, removeObject } from "./catalog-storage";
import { pinNames, pinText } from "../../shared/feed-names.mjs";
import {
  type AppEnv,
  type C,
  type Environ,
  fail,
  one,
  rows,
  sql,
  json,
  admin,
  actor,
  audit,
  id,
  textField,
  flag,
} from "./common";
import {
  businessDay,
  emptyCounts,
  planRefresh,
  terms,
  norm,
} from "./domain.mjs";
import { dirtyAll, compensate } from "./publishing";
import { archiveLines } from "./recycle-bin";
import { appendLives } from "./live.mjs";
import { feedDocument } from "./feed-document.mjs";
import { isFeedUrl } from "./feed-url.mjs";
const now = () => Date.now();
const b64 = (v: Uint8Array) =>
  btoa(Array.from(v, (x) => String.fromCharCode(x)).join(""));
const unb64 = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
async function key(e: Environ) {
  if (!e.CATALOG_KEY) fail(503, "catalog_key_missing");
  let k;
  try {
    k = unb64(e.CATALOG_KEY);
  } catch {
    fail(503, "catalog_key_invalid");
  }
  if (k.length !== 32) fail(503, "catalog_key_invalid");
  return crypto.subtle.importKey("raw", k, { name: "AES-GCM" }, false, [
    "encrypt",
    "decrypt",
  ]);
}
export async function seal(e: Environ, s: string) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  return (
    b64(iv) +
    "." +
    b64(
      new Uint8Array(
        await crypto.subtle.encrypt(
          { name: "AES-GCM", iv },
          await key(e),
          new TextEncoder().encode(s),
        ),
      ),
    )
  );
}
export async function open(e: Environ, s: string) {
  const [iv, enc] = s.split(".");
  return new TextDecoder().decode(
    await crypto.subtle.decrypt(
      { name: "AES-GCM", iv: unb64(iv) },
      await key(e),
      unb64(enc),
    ),
  );
}
export function publishable(v: unknown): boolean {
  if (typeof v === "string") {
    if (/[\r\n]/.test(v) || /\b(?:bearer|basic)\s+\S+/i.test(v)) return false;
    if (/^[a-z][\w+.-]*:\/\//i.test(v)) {
      try {
        const u = new URL(v.split(";md5;")[0]);
        return (
          (u.protocol === "https:" || u.protocol === "http:") &&
          !u.username &&
          !u.password &&
          !u.search &&
          !u.hash
        );
      } catch {
        return false;
      }
    }
    return true;
  }
  if (Array.isArray(v)) return v.every(publishable);
  if (v && typeof v === "object")
    return Object.entries(v).every(
      ([k, x]) =>
        !/(?:cookie|header|token|passwor[d]|secret|authorization|credential)/i.test(
          k,
        ) && publishable(x),
    );
  return typeof v === "number" || typeof v === "boolean" || v === null;
}
async function resourceKey(u: string) {
  const hash = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(u),
  );
  return (
    "feed-cache/v1/" +
    Array.from(new Uint8Array(hash), (x) =>
      x.toString(16).padStart(2, "0"),
    ).join("")
  );
}
type ReplayBody = { etag: string; modified: string; body: string };
async function previous(e: Environ, k: string): Promise<ReplayBody | null> {
  try {
    const body = await getObject(e, k);
    if (!body || body.length > 2100000) return null;
    const v = JSON.parse(await open(e, body));
    if (
      typeof v.body !== "string" ||
      typeof v.etag !== "string" ||
      typeof v.modified !== "string"
    )
      return null;
    return v;
  } catch {
    return null;
  }
}
function validator(s: string | null) {
  return s && s.length <= 512 && !/[\r\n]/.test(s) ? s : "";
}
// Some source directories expose a public "copy primary interface" button.
// Follow only one explicitly labelled same-host address, never scripts or arbitrary links.
async function primaryInterface(html: string, page: string) {
  const parent = new URL(page);
  const candidates = new Set<string>();
  const parser = new HTMLRewriter().on('[data-type="copy"][data-url][data-badge]', {
    element(el) {
      const group = el.getAttribute("data-category")?.trim() ?? "";
      if (!/^(?:空壳|TVBox|影视)接口$/i.test(group) ||
          el.getAttribute("data-badge")?.trim() !== "主用") return;
      candidates.add(el.getAttribute("data-url")?.trim() ?? "");
    },
  });
  await parser.transform(new Response(html)).body?.pipeTo(new WritableStream());
  if (candidates.size !== 1) return null;
  const [raw] = candidates;
  if (!isFeedUrl(raw)) return null;
  const target = new URL(raw);
  if (target.hostname !== parent.hostname || target.protocol !== parent.protocol ||
      target.href === parent.href || target.search) return null;
  return target.href;
}

// Only these stable codes may cross the admin API or be kept in run records.
function feedError(error: unknown) {
  const code = error instanceof Error ? error.message : "";
  if (["feed_timeout", "feed_unreachable", "feed_html", "feed_limits",
       "unapproved_feed", "duplicate_key", "invalid_config"].includes(code)) return code;
  if (["invalid_site", "invalid_lives", "unpublishable_site"].includes(code)) return "invalid_config";
  if (["too_many_sites", "duplicate_or_large"].includes(code)) return "feed_limits";
  return "feed_refresh_failed";
}
// Read all six filters from the same feed revision, including on 304 replay.
// Omitted PATCH/preview fields inherit the saved rule. An empty value clears it.
export function feedRules(body: Record<string, unknown>, saved?: Record<string, unknown> | null) {
  function read(key: string, column = key) {
    const value = body[key] ?? saved?.[column] ?? "";
    if (typeof value !== "string" && !(Array.isArray(value) && value.every(v => typeof v === "string")))
      fail(400, "invalid");
    if (column === "include_list" || column === "live_include_list") return pinText(pinNames(value));
    return terms(value).join(",");
  }
  return {
    allowlist: read("allowlist"),
    denylist: read("denylist"),
    includeList: read("includeList", "include_list"),
    liveAllowlist: read("liveAllowlist", "live_allowlist"),
    liveDenylist: read("liveDenylist", "live_denylist"),
    liveIncludeList: read("liveIncludeList", "live_include_list"),
  };
}
function summary() {
  return {
    counts: emptyCounts(),
    kept: [] as string[],
    excluded: [] as { name: string; reason: string }[],
  };
}
export async function collect(
  e: Environ,
  url: string,
  rules: ReturnType<typeof feedRules>,
  save = false,
) {
  const visited = new Set<string>();
  let requests = 0,
    size = 0;
  const stop = now() + 10000;
  const all: any[] = [];
  const vod = summary(), live = summary();
  const vodPlayback = new Set<string>(), livePlayback = new Set<string>();
  const counts = emptyCounts();
  const excluded: typeof vod.excluded = [];
  async function readBody(stream: ReadableStream<Uint8Array>) {
    const reader = stream.getReader();
    const chunks: Uint8Array[] = [];
    let length = 0;
    while (true) {
      const r = await reader.read();
      if (r.done) break;
      size += r.value.length;
      if (size > 1024 * 1024 || now() >= stop) {
        await reader.cancel();
        throw Error(size > 1024 * 1024 ? "feed_limits" : "feed_timeout");
      }
      length += r.value.length;
      chunks.push(r.value);
    }
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const part of chunks) {
      bytes.set(part, offset);
      offset += part.length;
    }
    try {
      return new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(bytes);
    } catch {
      throw Error("invalid_config");
    }
  }
  async function readDocument(raw: string, tvbox: boolean, directory: boolean) {
    let u = raw;
    for (let hop = 0; hop < 4; hop++) {
      if (!isFeedUrl(u)) throw Error("unapproved_feed");
      if (++requests > 24) throw Error("feed_limits");
      // Validators from a web page or the other client must never select a body.
      const cacheKey = await resourceKey(tvbox ? "tvbox:" + u : u);
      const prior = await previous(e, cacheKey);
      const headers: Record<string, string> = { Accept: "application/json" };
      if (tvbox) headers["User-Agent"] = "okhttp/3.15";
      if (prior?.etag) headers["If-None-Match"] = prior.etag;
      if (prior?.modified) headers["If-Modified-Since"] = prior.modified;
      if (now() >= stop) throw Error("feed_timeout");
      const signal = AbortSignal.timeout(Math.max(1, stop - now()));
      let response: Response, rawBody: string, fromCache = false;
      try {
        response = await fetch(u, { redirect: "manual", signal, headers });
        if ([301, 302, 303, 307, 308].includes(response.status)) {
          const loc = response.headers.get("location");
          await response.body?.cancel();
          if (!loc) throw Error("bad_redirect");
          u = new URL(loc, u).href;
          continue;
        }
        if (response.status === 304 && prior) {
          fromCache = true;
          response = new Response(prior.body);
        }
        if (!response.ok || !response.body) {
          await response.body?.cancel();
          if (tvbox && response.status === 406) return null;
          throw Error("feed_unreachable");
        }
        rawBody = await readBody(response.body);
      } catch (error) {
        if (signal.aborted || now() >= stop) throw Error("feed_timeout");
        if (error instanceof Error && ["feed_limits", "invalid_config"].includes(error.message)) throw error;
        throw Error("feed_unreachable");
      }
      let data;
      try {
        data = feedDocument(rawBody);
      } catch (error) {
        // Retry from the entry point, not the browser's final download page.
        if (error instanceof Error && error.message === "feed_html") {
          if (directory) {
            const entry = await primaryInterface(rawBody, u);
            if (entry) return { entry };
          }
          if (tvbox) return null;
        }
        throw error;
      }
      if (save && !fromCache) {
        const etag = validator(response.headers.get("ETag")),
          modified = validator(response.headers.get("Last-Modified"));
        if (etag || modified) {
          const value = JSON.stringify({ etag, modified, body: rawBody });
          await putObject(e, cacheKey, await seal(e, value));
        } else if (prior) await removeObject(e, cacheKey);
      }
      return { data, u };
    }
    throw Error("feed_limits");
  }
  async function load(raw: string, depth: number, directory = false): Promise<void> {
    if (!isFeedUrl(raw)) throw Error("unapproved_feed");
    const entry = new URL(raw).href;
    if (depth > 3 || visited.has(entry) || visited.size >= 16)
      throw Error("feed_limits");
    visited.add(entry);
    const doc = await readDocument(entry, true, directory) ??
      await readDocument(entry, false, directory);
    if (!doc) throw Error("invalid_config");
    if (doc.entry !== undefined) return load(doc.entry, depth);
    const { data, u } = doc;
    if (Array.isArray(data.sites) || Array.isArray(data.lives)) {
      const sites = planRefresh({ ...data, sites: data.sites ?? [] }, u,
        rules.allowlist, rules.denylist, publishable, rules.includeList, vodPlayback);
      const streams = { counts: emptyCounts(), kept: [], excluded: [] };
      appendLives(streams, data, u, rules.liveAllowlist, rules.liveDenylist,
        publishable, rules.liveIncludeList, livePlayback);
      const prefix = depth === 0 ? "root" : new URL(u).origin + new URL(u).pathname;
      for (const [got, group] of [[sites, vod], [streams, live]] as const) {
        group.excluded.push(...got.excluded);
        excluded.push(...got.excluded);
        for (const k of Object.keys(counts) as (keyof typeof counts)[]) {
          group.counts[k] += got.counts[k];
          counts[k] += got.counts[k];
        }
        for (const line of got.kept) {
          if (!publishable(line.site)) throw Error("unpublishable_site");
          group.kept.push(line.site.name);
          all.push({ identity: prefix + "|" + line.identity, site: line.site });
        }
      }
      if (data.sites?.length || !Array.isArray(data.urls) || !data.urls.length) return;
    }
    if (!Array.isArray(data.urls) || !data.urls.length)
      throw Error("invalid_config");
    for (const child of data.urls) {
      if (!child || typeof child.url !== "string" || !child.url.trim())
        throw Error("invalid_config");
      let url: URL;
      try {
        url = new URL(child.url, u);
      } catch {
        throw Error("unapproved_feed");
      }
      await load(url.href, depth + 1);
    }
  }
  await load(url, 0, true);
  if (
    all.length > 5000 ||
    new Set(all.map((x) => x.identity)).size !== all.length
  )
    throw Error("duplicate_or_large");
  return { kept: all, excluded, counts, vod, live };
}
const eligible =
  "(f.enabled=1 OR EXISTS(SELECT 1 FROM feed_flags ff JOIN users u ON ff.user_id=u.id WHERE ff.feed_id=f.id AND ff.enabled=1 AND u.enabled=1 AND u.role='vip'))";
export async function enqueueFeed(
  e: Environ,
  fid: string,
  kind: "manual" | "daily" | "restore",
  day: string | null,
  requestId?: string,
) {
  const rid = requestId ?? id();
  const r = await e.DB.batch([
    sql(
      e,
      `INSERT OR IGNORE INTO runs(id,feed_id,kind,day,generation,config_revision,status) SELECT ?,f.id,?,?,f.generation+1,f.revision,'pending' FROM feeds f WHERE f.id=?` +
        (kind === "daily" ? " AND " + eligible : ""),
      rid,
      kind,
      day,
      fid,
    ),
    sql(
      e,
      "UPDATE feeds SET generation=(SELECT generation FROM runs WHERE id=?) WHERE id=? AND generation<(SELECT generation FROM runs WHERE id=?)",
      rid,
      fid,
      rid,
    ),
    sql(
      e,
      "INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT 'fetch:'||id,'fetch',id,config_revision,? FROM runs WHERE id=?",
      now(),
      rid,
    ),
  ]);
  if (!r[0].meta.changes && day) {
    return (
      (
        await one(
          e,
          "SELECT id FROM runs WHERE feed_id=? AND kind=? AND day=?",
          fid,
          kind,
          day,
        )
      )?.id ?? null
    );
  }
  return rid;
}
export async function daily(e: Environ, ms: number) {
  // Enqueue the entire business day atomically, instead of three D1 calls per feed.
  // Unique(feed_id,kind,day) makes a repeated scheduled delivery idempotent.
  const day=businessDay(ms);
  const uuidSql="lower(hex(randomblob(4)))||'-'||lower(hex(randomblob(2)))||'-4'||substr(lower(hex(randomblob(2))),2)||'-'||substr('89ab',1+(abs(random()%4)),1)||substr(lower(hex(randomblob(2))),2)||'-'||lower(hex(randomblob(6)))";
  await e.DB.batch([
    sql(e,"INSERT OR IGNORE INTO runs(id,feed_id,kind,day,generation,config_revision,status) SELECT "+uuidSql+",f.id,'daily',?,f.generation+1,f.revision,'pending' FROM feeds f WHERE "+eligible+" AND NOT EXISTS(SELECT 1 FROM runs r WHERE r.feed_id=f.id AND r.kind='daily' AND r.day=?)",day,day),
    sql(e,"UPDATE feeds SET generation=(SELECT r.generation FROM runs r WHERE r.feed_id=feeds.id AND r.kind='daily' AND r.day=?) WHERE EXISTS(SELECT 1 FROM runs r WHERE r.feed_id=feeds.id AND r.kind='daily' AND r.day=? AND feeds.generation<r.generation)",day,day),
    sql(e,"INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT 'fetch:'||id,'fetch',id,config_revision,? FROM runs WHERE kind='daily' AND day=? AND status='pending'",now(),day)
  ]);
  await compensate(e);
}
export async function runFetch(e: Environ, rid: string) {
  const r = await one(
    e,
    "SELECT r.*,f.url_cipher,f.allowlist,f.denylist,f.include_list,f.live_allowlist,f.live_denylist,f.live_include_list,f.revision AS live_revision,f.generation AS live_generation FROM runs r JOIN feeds f ON f.id=r.feed_id WHERE r.id=?",
    rid,
  );
  if (!r || r.status === "success" || r.status === "stale") return;
  if (
    r.generation !== r.live_generation ||
    r.config_revision !== r.live_revision
  ) {
    await sql(e, "UPDATE runs SET status='stale' WHERE id=?", rid).run();
    return;
  }
  await sql(
    e,
    "UPDATE runs SET started_at=COALESCE(started_at,?),attempts=attempts+1 WHERE id=?",
    now(),
    rid,
  ).run();
  try {
    const result = await collect(
      e,
      await open(e, r.url_cipher),
      feedRules({}, r),
      true,
    );
    const old = await rows(
      e,
      "SELECT id,identity,payload,ordinal FROM lines WHERE feed_id=?",
      r.feed_id,
    );
    const was = new Map(old.map((x) => [x.identity, x]));
    const matched = new Set<string>();
    let added = 0,
      changed = 0;
    const batch = [];
    const guard =
      "EXISTS(SELECT 1 FROM runs r JOIN feeds f ON r.feed_id=f.id WHERE r.id=? AND r.status NOT IN('success','stale') AND r.config_revision=f.revision AND r.generation=f.generation)";
    batch.push(sql(e, "DELETE FROM staged_lines WHERE run_id=?", rid));
    for (let i = 0; i < result.kept.length; i += 40) {
      const list = result.kept.slice(i, i + 40).map((x, j) => {
        matched.add(x.identity);
        const prev = was.get(x.identity),
          payload = JSON.stringify(x.site);
        if (!prev) added++;
        else if (prev.payload !== payload || prev.ordinal !== i + j) changed++;
        return {
          identity: x.identity,
          id: prev?.id ?? id(),
          name: x.site.name,
          ordinal: i + j,
          payload,
        };
      });
      batch.push(
        sql(
          e,
          "INSERT INTO staged_lines SELECT ?,json_extract(value,'$.identity'),value FROM json_each(?) WHERE " +
            guard,
          rid,
          JSON.stringify(list),
          rid,
        ),
      );
    }
    const removed = old.filter((x) => !matched.has(x.identity)).length;
    const missing = "feed_id=? AND identity NOT IN(SELECT identity FROM staged_lines WHERE run_id=?) AND " + guard;
    batch.push(
      archiveLines(e, missing, r.feed_id, rid, rid),
      sql(e, "DELETE FROM lines WHERE " + missing, r.feed_id, rid, rid),
      // An upstream return keeps the original ID and local choices. Always take
      // the live name, payload and source order from the new validated response.
      sql(e, `INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal,priority_override,remark)
        SELECT COALESCE(b.id,json_extract(s.payload,'$.id')),'subscription_lines',?,s.identity,
          json_extract(s.payload,'$.name'),json_extract(s.payload,'$.payload'),COALESCE(b.enabled,1),
          json_extract(s.payload,'$.ordinal'),b.priority_override,COALESCE(b.remark,'')
        FROM staged_lines s LEFT JOIN recycled_lines b ON b.feed_id=? AND b.identity=s.identity
        WHERE s.run_id=? AND ` + guard +
        ` ON CONFLICT(feed_id,identity) DO UPDATE SET name=excluded.name,payload=excluded.payload,ordinal=excluded.ordinal`,
        r.feed_id, r.feed_id, rid, rid),
    );
    // Materialize defaults only on creation, not on every refresh (per-row explicit follows survive).
    const newIds = result.kept
      .filter((x) => !was.has(x.identity))
      .map((x) => x.identity);
    for (let i = 0; i < newIds.length; i += 50)
      batch.push(
        sql(
          e,
          `INSERT OR IGNORE INTO line_flags SELECT d.user_id,l.id,l.enabled FROM category_defaults d JOIN lines l WHERE d.category='subscription_lines' AND d.follow=0 AND l.feed_id=? AND l.identity IN(SELECT value FROM json_each(?)) AND ` +
            guard,
          r.feed_id,
          JSON.stringify(newIds.slice(i, i + 50)),
          rid,
        ),
      );
    // An unchanged source must not rewrite its entire catalog or keep a staging copy per run.
    if (!added && !changed && !removed) batch.length=0;
    batch.push(sql(e,"DELETE FROM staged_lines WHERE run_id=?",rid));
    batch.push(
      sql(
        e,
        "UPDATE runs SET status='success',error=NULL,counts=? WHERE id=? AND " +
          guard,
        JSON.stringify({
          ...result.counts,
          vod: result.vod.counts,
          live: result.live.counts,
          before: old.length,
          after: result.kept.length,
          added,
          changed,
          removed,
        }),
        rid,
        rid,
      ),
    );
    if (added || changed || removed) batch.push(...dirtyAll(e, removed > 0));
    await e.DB.batch(batch);
    await compensate(e);
  } catch (x) {
    await sql(
      e,
      "UPDATE runs SET status='retry',error=? WHERE id=? AND status!='success'",
      feedError(x),
      rid,
    ).run();
    throw x;
  }
}
export function feedRoutes(app: Hono<AppEnv>) {
  app.get("/api/v2/admin/feeds", async (c) => {
    admin(c);
    return c.json(
      await rows(
        c.env,
        "SELECT id,name,allowlist,denylist,include_list AS includeList,live_allowlist AS liveAllowlist,live_denylist AS liveDenylist,live_include_list AS liveIncludeList,enabled,revision,generation,ordinal FROM feeds ORDER BY ordinal,id",
      ),
    );
  });
  app.get("/api/v2/admin/feeds/:id", async (c) => {
    admin(c);
    const feed = await one(
      c.env,
      "SELECT * FROM feeds WHERE id=?",
      c.req.param("id"),
    );
    if (!feed) fail(404, "not_found");
    c.header("Cache-Control", "private, no-store");
    const { id, name, enabled } = feed;
    return c.json({ id, name, enabled, ...feedRules({}, feed), url: await open(c.env, feed.url_cipher) });
  });
  for (const m of ["post", "patch"] as const)
    app[m](
      m === "post" ? "/api/v2/admin/feeds" : "/api/v2/admin/feeds/:id",
      async (c) => {
        admin(c);
        const b = await json(c),
          fid = m === "post" ? id() : c.req.param("id")!;
        const prior =
          m === "post"
            ? null
            : await one(c.env, "SELECT * FROM feeds WHERE id=?", fid);
        if (m === "patch" && !prior) fail(404, "not_found");
        const raw = b.url ?? (prior ? await open(c.env, prior.url_cipher) : "");
        if (!isFeedUrl(raw)) fail(400, "unapproved_feed");
        const name = textField(b.name ?? prior?.name),
          rules = feedRules(b, prior),
          enabled =
            b.enabled === undefined ? (prior?.enabled ?? 1) : flag(b.enabled),
          cipher = await seal(c.env, raw);
        const batch = [
          m === "post"
            ? sql(
                c.env,
                "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist,include_list,live_allowlist,live_denylist,live_include_list,enabled) VALUES(?,?,?,?,?,?,?,?,?,?)",
                fid,
                name,
                cipher,
                rules.allowlist,
                rules.denylist,
                rules.includeList,
                rules.liveAllowlist,
                rules.liveDenylist,
                rules.liveIncludeList,
                enabled,
              )
            : sql(
                c.env,
                "UPDATE feeds SET name=?,url_cipher=?,allowlist=?,denylist=?,include_list=?,live_allowlist=?,live_denylist=?,live_include_list=?,enabled=?,revision=revision+1 WHERE id=?",
                name,
                cipher,
                rules.allowlist,
                rules.denylist,
                rules.includeList,
                rules.liveAllowlist,
                rules.liveDenylist,
                rules.liveIncludeList,
                enabled,
                fid,
              ),
        ];
        if (m === "post")
          batch.push(
            sql(
              c.env,
              "INSERT INTO feed_flags SELECT user_id,?,? FROM category_defaults WHERE category='feeds' AND follow=0",
              fid,
              enabled,
            ),
          );
        await c.env.DB.batch([
          ...batch,
          ...dirtyAll(c.env),
          audit(c.env, actor(c).id, "save_feed", fid),
        ]);
        const rid = await enqueueFeed(c.env, fid, "manual", null);
        c.executionCtx.waitUntil(compensate(c.env));
        return c.json({ id: fid, runId: rid });
      },
    );
  app.delete("/api/v2/admin/feeds/:id", async (c) => {
    admin(c);
    const fid = c.req.param("id");
    await c.env.DB.batch([
      sql(c.env, "DELETE FROM feeds WHERE id=?", fid),
      ...dirtyAll(c.env, true),
    ]);
    c.executionCtx.waitUntil(compensate(c.env));
    return c.json({ ok: true });
  });
  async function preview(c: C) {
    admin(c);
    const fid = c.req.param("id");
    const f = fid ? await one(c.env, "SELECT * FROM feeds WHERE id=?", fid) : null;
    if (fid && !f) fail(404, "not_found");
    const b = await json(c);
    const url = b.url ?? (f ? await open(c.env, f.url_cipher) : "");
    if (!isFeedUrl(url)) fail(400, "unapproved_feed");
    const p = await collect(
      c.env,
      url,
      feedRules(b, f),
    ).catch((error) => {
      const code = feedError(error);
      if (code === "feed_refresh_failed") throw error;
      fail(code === "feed_timeout" ? 504 : code === "feed_unreachable" ? 502 : 422, code);
    });
    c.header("Cache-Control", "private, no-store");
    return c.json({
      counts: p.counts,
      kept: p.kept.map((x) => x.site.name),
      excluded: p.excluded,
      vod: p.vod,
      live: p.live,
    });
  }
  app.post("/api/v2/admin/feeds/preview", preview);
  app.post("/api/v2/admin/feeds/:id/preview", preview);
  app.post("/api/v2/admin/feeds/:id/refresh", async (c) => {
    admin(c);
    const f = c.req.param("id");
    if (!(await one(c.env, "SELECT id FROM feeds WHERE id=?", f)))
      fail(404, "not_found");
    const runId = await enqueueFeed(c.env, f, "manual", null);
    c.executionCtx.waitUntil(compensate(c.env));
    return c.json({ runId }, 202);
  });
  app.get("/api/v2/admin/runs", async (c) => {
    admin(c);
    return c.json(
      await rows(
        c.env,
        "SELECT id,feed_id,kind,day,status,error,counts,queued_at,started_at,finished_at,attempts FROM runs ORDER BY rowid DESC LIMIT 100",
      ),
    );
  });
  app.get("/api/v2/admin/runs/:id", async (c) => {
    admin(c);
    const r = await one(
      c.env,
      "SELECT id,feed_id,kind,day,status,error,counts,queued_at,started_at,finished_at,attempts FROM runs WHERE id=?",
      c.req.param("id"),
    );
    if (!r) fail(404, "not_found");
    return c.json(r);
  });
  app.post("/api/v2/admin/lines/tags/batch", async (c) => {
    admin(c);
    const b = await json(c),
      ids = b.lineIds,
      tags = b.tagIds;
    if (
      !Array.isArray(ids) ||
      ids.length === 0 ||
      ids.length > 500 ||
      !Array.isArray(tags) ||
      tags.length > 100 ||
      new Set(ids).size !== ids.length ||
      new Set(tags).size !== tags.length ||
      !["add", "remove"].includes(b.operation)
    )
      fail(400, "invalid");
    const li = JSON.stringify(ids.map((i) => textField(i, 128))),
      ta = JSON.stringify(tags.map((s) => textField(s, 128)));
    const guard =
      "(SELECT COUNT(*) FROM lines WHERE id IN(SELECT value FROM json_each(?)))=json_array_length(?) AND (SELECT COUNT(*) FROM tags WHERE id IN(SELECT value FROM json_each(?)))=json_array_length(?)";
    const execute =
      b.operation === "add"
        ? "INSERT OR IGNORE INTO line_tags(line_id,tag_id) SELECT l.value,t.value FROM json_each(?) l CROSS JOIN json_each(?) t WHERE " +
          guard
        : "DELETE FROM line_tags WHERE line_id IN(SELECT value FROM json_each(?)) AND tag_id IN(SELECT value FROM json_each(?)) AND " +
          guard;
    const out = await c.env.DB.batch([
      sql(c.env, "SELECT (" + guard + ") AS valid", li, li, ta, ta),
      sql(c.env, execute, li, ta, li, li, ta, ta),
    ]);
    if (!(out[0].results as any[])[0]?.valid) fail(409, "catalog_changed");
    return c.json({ ok: true, changes: out[1].meta.changes });
  });
  app.get("/api/v2/admin/tags", async (c) => {
    admin(c);
    return c.json(
      await rows(c.env, "SELECT id,name FROM tags ORDER BY normalized"),
    );
  });
  app.post("/api/v2/admin/tags", async (c) => {
    admin(c);
    const b = await json(c),
      n = textField(b.name, 50),
      tid = id();
    await sql(c.env, "INSERT INTO tags VALUES(?,?,?)", tid, n, norm(n)).run();
    return c.json({ id: tid }, 201);
  });
  app.patch("/api/v2/admin/tags/:id", async (c) => {
    admin(c);
    const tid = c.req.param("id"),
      body = await json(c),
      name = textField(body.name, 50),
      normalized = norm(name);
    const changed = await sql(
      c.env,
      "UPDATE tags SET name=?,normalized=? WHERE id=? AND NOT EXISTS (SELECT 1 FROM tags WHERE normalized=? AND id<>?)",
      name,
      normalized,
      tid,
      normalized,
      tid,
    ).run();
    if (!changed.meta.changes) {
      if (!(await one(c.env, "SELECT id FROM tags WHERE id=?", tid)))
        fail(404, "not_found");
      fail(409, "name_in_use");
    }
    return c.json({ ok: true });
  });
  app.delete("/api/v2/admin/tags/:id", async (c) => {
    admin(c);
    const changed = await sql(
      c.env,
      "DELETE FROM tags WHERE id=?",
      c.req.param("id"),
    ).run();
    if (!changed.meta.changes) fail(404, "not_found");
    return c.json({ ok: true });
  });
  app.put("/api/v2/admin/lines/:id/tags", async (c) => {
    admin(c);
    const lid = c.req.param("id"),
      b = await json(c);
    if (
      !Array.isArray(b.tagIds) ||
      b.tagIds.length > 100 ||
      new Set(b.tagIds).size !== b.tagIds.length
    )
      fail(400, "invalid");
    if (!(await one(c.env, "SELECT id FROM lines WHERE id=?", lid)))
      fail(404, "not_found");
    await c.env.DB.batch([
      sql(c.env, "DELETE FROM line_tags WHERE line_id=?", lid),
      ...b.tagIds.map((t: string) =>
        sql(c.env, "INSERT INTO line_tags VALUES(?,?)", lid, textField(t)),
      ),
      ...dirtyAll(c.env),
    ]);
    c.executionCtx.waitUntil(compensate(c.env));
    return c.json({ ok: true });
  });
}
