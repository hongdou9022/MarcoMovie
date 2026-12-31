import type { Hono } from "hono";
import { actor, admin, fail, json, one, sql, type AppEnv, type Environ } from "./common";
import { browserOwner } from "./private-settings";
import { UPDATE_SPKI } from "./update-key";
import {
  advanceHistory, deviceRequest, matchUpdate, MAX_INDEX, normalizeRepository, updateSettings, verifyIndex,
} from "../../shared/update-policy.mjs";

const HOUR = 3600000, LEASE = 30000;
const select = "SELECT * FROM client_updates WHERE id=1";
type Row = {
  revision: number; provider: string; repository: string; enabled: number; allow_preview: number;
  interval_hours: number; proxies: string; state: string; last_attempt: number; last_success: number;
  next_check: number; lease_until: number; etag: string; manifest: string; expires_at: number;
  serial: number; history: string;
};
const read = async (env: Environ): Promise<Row> => (await one(env, select)) ?? fail(503, "updates_unavailable");
const settings = (r: Row) => ({
  revision: r.revision, provider: r.provider, repository: r.repository, enabled: !!r.enabled,
  allowPreview: !!r.allow_preview, intervalHours: r.interval_hours, proxies: JSON.parse(r.proxies),
});

async function cached(r: Row, now: number) {
  if (!r.manifest || r.expires_at <= now) return null;
  try {
    const result = await verifyIndex(r.manifest, r.repository, now, UPDATE_SPKI);
    return result.doc.serial === r.serial && result.doc.expiresAt === r.expires_at ? result : null;
  } catch {
    return null;
  }
}
async function describe(r: Row) {
  const now = Date.now(), data = await cached(r, now);
  let state = r.state;
  if (r.lease_until > now) state = "checking";
  else if (r.manifest && r.expires_at <= now) state = "expired";
  else if (r.manifest && !data) state = "invalid_manifest";
  else if (r.lease_until) state = "unavailable";
  return {
    settings: settings(r),
    status: {
      state, lastAttempt: r.last_attempt, lastSuccess: r.last_success,
      nextCheck: r.enabled ? r.next_check : 0, expiresAt: r.expires_at,
      cached: !!data && !["ready", "empty", "checking"].includes(state),
    },
    releases: data ? data.doc.releases.map((v: any) => ({
      platform: v.platform, channel: v.channel, versionName: v.versionName, build: v.build,
      minOS: v.minOS, abis: Object.keys(v.artifacts),
    })) : [],
  };
}
async function save(env: Environ, body: unknown) {
  let next;
  try { next = updateSettings(body); } catch { return fail(400, "invalid_settings"); }
  const before = await read(env);
  if (before.revision !== next.revision) fail(409, "conflict");
  const change = before.repository.toLowerCase() !== next.repository.toLowerCase();
  // Never copy an old cache snapshot back over a concurrent refresh.
  const clear = change ? ",manifest='',etag='',state='never',serial=0,last_attempt=0,last_success=0,expires_at=0,history='{}'" : "";
  const now = Date.now();
  const result = await sql(env, `UPDATE client_updates SET revision=revision+1,
    repository=?,enabled=?,allow_preview=?,interval_hours=?,proxies=?,lease_until=0,
    next_check=CASE WHEN ?=0 THEN 0 WHEN ?=1 OR enabled=0 OR last_attempt=0 OR lease_until<>0 THEN ?
      WHEN interval_hours<>? THEN max(?,last_attempt+?) ELSE next_check END` +
    clear + " WHERE id=1 AND revision=?", next.repository, +next.enabled, +next.allowPreview,
    next.intervalHours, JSON.stringify(next.proxies), +next.enabled, +change, now,
    next.intervalHours, now, next.intervalHours * HOUR, next.revision).run();
  if (result.meta.changes !== 1) fail(409, "conflict");
  return describe(await read(env));
}
async function readLimited(response: Response) {
  if (!response.body || Number(response.headers.get("Content-Length")) > MAX_INDEX) {
    await response.body?.cancel();
    throw Error("size");
  }
  const reader = response.body.getReader();
  const bytes = new Uint8Array(MAX_INDEX);
  let used = 0;
  for (;;) {
    const part = await reader.read();
    if (part.done) break;
    if (part.value.length > MAX_INDEX - used) {
      await reader.cancel();
      throw Error("size");
    }
    bytes.set(part.value, used);
    used += part.value.length;
  }
  return new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(bytes.subarray(0, used));
}
function retryDelay(headers: Headers, now: number) {
  const value = headers.get("Retry-After") ?? "";
  const after = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - now;
  const reset = Number(headers.get("X-RateLimit-Reset")) * 1000 - now;
  return Math.max(0, Math.min(24 * HOUR, Math.max(after || 0, reset || 0)));
}
function safeETag(tag: string | null): string {
  return tag && /^(?:W\/)?"[\x21\x23-\x7e]{1,240}"$/.test(tag) ? tag : "";
}
type Result = {
  state: string; etag?: string; manifest?: string; expires?: number;
  serial?: number; history?: string; retry?: number; success?: boolean;
};
async function refresh(r: Row): Promise<Result> {
  try {
    if (normalizeRepository(r.repository) !== r.repository) return { state: "invalid_manifest" };
  } catch { return { state: "invalid_manifest" }; }
  const known = await cached(r, Date.now());
  const abort = new AbortController();
  const timeout = setTimeout(() => abort.abort(), 12000);
  try {
    const headers = new Headers({ Accept: "application/json", "User-Agent": "CloudTV-Update/1", "Cache-Control": "no-cache" });
    if (known && safeETag(r.etag)) headers.set("If-None-Match", r.etag);
    const response = await fetch("https://raw.githubusercontent.com/" + r.repository + "/cloudtv/updates/index.json", {
      headers, signal: abort.signal, redirect: "manual",
    });
    const now = Date.now();
    if (response.status !== 200) {
      await response.body?.cancel();
      if (response.status === 304 && known && r.expires_at > now && headers.has("If-None-Match"))
        return { state: known.doc.releases.length ? "ready" : "empty", success: true };
      if (response.status === 404 && !r.manifest) return { state: "empty", success: true };
      const limited = response.status === 429 || (response.status === 403 &&
        (response.headers.has("Retry-After") || response.headers.get("X-RateLimit-Remaining") === "0"));
      return { state: limited ? "rate_limited" : "unavailable", retry: retryDelay(response.headers, now) };
    }
    try {
      const raw = await readLimited(response);
      const { doc, envelope } = await verifyIndex(raw, r.repository, Date.now(), UPDATE_SPKI);
      if (doc.serial < r.serial || (doc.serial === r.serial && envelope.payload !== JSON.parse(r.manifest).payload)) {
        throw Error("stale");
      }
      const history = advanceHistory(JSON.parse(r.history), doc.releases);
      return {
        state: doc.releases.length ? "ready" : "empty", success: true,
        etag: safeETag(response.headers.get("ETag")), manifest: raw, history: JSON.stringify(history),
        expires: doc.expiresAt, serial: doc.serial,
      };
    } catch {
      return { state: abort.signal.aborted ? "unavailable" : "invalid_manifest" };
    }
  } catch {
    return { state: "unavailable" };
  } finally {
    clearTimeout(timeout);
  }
}

// Conditional D1 writes serialize different isolates. No network request is
// made inside a DB transaction or in the device endpoint.
export async function checkUpdates(env: Environ, revision?: number) {
  const now = Date.now(), manual = revision !== undefined;
  const due = manual ? "" : " AND enabled=1 AND next_check<=? AND lease_until<=?";
  const params = manual ? [] : [now, now];
  const r: Row | null = await one(env, select + due, ...params);
  if (!r) {
    if (manual) fail(503, "updates_unavailable");
    return;
  }
  if (manual && revision !== r.revision) fail(409, "conflict");
  const lease = now + LEASE;
  const claim = await sql(env, "UPDATE client_updates SET lease_until=?,last_attempt=? " +
    "WHERE id=1 AND revision=? AND lease_until<=? AND last_attempt=?" + due,
    lease, now, r.revision, now, r.last_attempt, ...params).run();
  if (claim.meta.changes !== 1) {
    if (manual) fail(409, (await read(env)).revision !== revision ? "conflict" : "check_running");
    return;
  }
  const result = await refresh(r);
  const done = Date.now();
  const next = r.enabled ? done + Math.max(r.interval_hours * HOUR, result.retry || 0) : 0;
  const changed = await sql(env, `UPDATE client_updates SET lease_until=0,state=?,last_success=?,next_check=?,
    etag=?,manifest=?,expires_at=?,serial=?,history=? WHERE id=1 AND revision=? AND lease_until=? AND last_attempt=?`,
    result.state, result.success ? done : r.last_success, next, result.etag ?? r.etag,
    result.manifest ?? r.manifest, result.expires ?? r.expires_at, result.serial ?? r.serial,
    result.history ?? r.history, r.revision, lease, now).run();
  if (manual && changed.meta.changes !== 1) fail(409, "conflict");
}

export function updateRoutes(app: Hono<AppEnv>) {
  const path = "/api/v2/admin/updates";
  app.get(path, async c => {
    admin(c); browserOwner(c);
    return c.json(await describe(await read(c.env)));
  });
  app.patch(path, async c => {
    admin(c); browserOwner(c);
    return c.json(await save(c.env, await json(c, 8192)));
  });
  app.post(path + "/check", async c => {
    admin(c); browserOwner(c);
    const body = await json(c, 1024);
    if (!body || Object.keys(body).length !== 1 || !Number.isSafeInteger(body.revision) || body.revision < 0)
      fail(400, "invalid_settings");
    await checkUpdates(c.env, body.revision);
    return c.json(await describe(await read(c.env)));
  });
  app.get("/api/v2/me/updates", async c => {
    const user = actor(c);
    if (user.role !== "vip") fail(403, "vip_required");
    if (!user.device_id || !user.kind) fail(403, "wrong_device");
    let device;
    try { device = deviceRequest(user.kind, new URL(c.req.url).searchParams); }
    catch { return fail(400, "invalid_device"); }
    const r = await read(c.env);
    if (!r.enabled) return c.json({ state: "disabled" });
    if (!r.manifest && r.state === "empty") return c.json({ state: "empty" });
    return c.json(matchUpdate(device, settings(r), await cached(r, Date.now())));
  });
}
