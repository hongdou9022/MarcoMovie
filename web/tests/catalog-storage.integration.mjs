import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readdir, readFile } from "node:fs/promises";
import { build } from "esbuild";
import { Miniflare } from "miniflare";

// Exercise the actual Worker module with local, disposable D1/R2 bindings.
// The test-only adapter lets the same data survive a switch between backends.
const adapter = `
import { getObject, putObject, removeObject, cleanupObjects } from "./worker/src/catalog-storage";
export default {
  async fetch(req, env) {
    const { pathname, searchParams } = new URL(req.url);
    const key = searchParams.get("key");
    const e = { DB: env.DB };
    if (env.SNAPSHOTS && !searchParams.has("unbound")) e.SNAPSHOTS = env.SNAPSHOTS;
    if (searchParams.has("r2")) e.CATALOG_STORAGE = "r2";
    if (pathname === "/read") {
      const value = await getObject(e, key);
      return value === null ? new Response(null, { status: 404 }) : new Response(value);
    }
    if (pathname === "/write") await putObject(e, key, await req.text());
    else if (pathname === "/remove") await removeObject(e, key);
    else if (pathname === "/cleanup") await cleanupObjects(e, Number(searchParams.get("now")));
    else throw Error("Unknown test operation");
    return new Response(null, { status: 204 });
  }
};`;
const bundle = await build({
  stdin: { contents: adapter, resolveDir: process.cwd(), sourcefile: "store-fixture.ts", loader: "ts" },
  write: false, bundle: true, format: "esm", platform: "browser", external: ["cloudflare:workers"],
});
const migrations = (await readdir("migrations")).filter(f => /^\d{4}_.+\.sql$/.test(f)).sort();
const digest = text => createHash("sha256").update(text).digest("hex");
const snapshot = (target, revision, body) =>
  `snapshots/${encodeURIComponent(target)}/${revision}/${digest(body)}.json`;
const cache = name => "feed-cache/v1/" + digest(name);

async function fixture(withR2, run) {
  const mf = new Miniflare({
    modules: true, script: bundle.outputFiles[0].text, compatibilityDate: "2025-11-01",
    d1Databases: ["DB"], ...(withR2 ? { r2Buckets: ["SNAPSHOTS"] } : {}),
  });
  try {
    const db = await mf.getD1Database("DB");
    for (const file of migrations) {
      const sql = await readFile("migrations/" + file, "utf8");
      await db.exec(sql.split(/\r?\n/).filter(line => line.trim() && !line.trim().startsWith("--")).join("\n"));
    }
    async function call(action, key, body, flags = {}) {
      const params = new URLSearchParams({ key, ...flags });
      const response = await mf.dispatchFetch("https://store.invalid/" + action + "?" + params,
        action === "read" ? {} : { method: "POST", body });
      if (action === "read" && response.status === 404) return null;
      const result = await response.text();
      assert.equal(response.status, action === "read" ? 200 : 204, action + ": " + result.slice(0, 180));
      return result;
    }
    await run({
      db,
      bucket: withR2 ? await mf.getR2Bucket("SNAPSHOTS") : undefined,
      get: (key, flags) => call("read", key, undefined, flags),
      put: (key, body, flags) => call("write", key, body, flags),
      remove: (key, flags) => call("remove", key, undefined, flags),
      cleanup: now => call("cleanup", "", undefined, { now }),
      parts: key => db.prepare("SELECT COUNT(*) FROM catalog_chunks WHERE object_key=?").bind(key).first("COUNT(*)"),
    });
  } finally {
    await mf.dispose();
  }
}

await fixture(false, async ({db, get, put, remove, cleanup, parts}) => {
  const body = JSON.stringify({ sites: [{ name: "一📺二🎬三".repeat(180000) }], lives: [], parses: [] });
  const key = snapshot("user:fixture", 1, body);
  assert.ok(Buffer.byteLength(body) > 2000000);
  await put(key, body);
  assert.ok(await parts(key) > 1);
  assert.ok(await get(key) === body, "every multibyte character survives chunking");
  await db.prepare("DELETE FROM catalog_chunks WHERE object_key=? AND part=1").bind(key).run();
  assert.equal(await get(key) === null, true, "missing chunk is a cache miss, never a partial object");
  await remove(key);
  assert.equal(await parts(key), 0);

  const mutable = cache("long");
  await put(mutable, "x".repeat(2020000));
  assert.ok(await parts(mutable) > 1);
  await put(mutable, "short");
  assert.equal(await get(mutable), "short");
  assert.equal(await parts(mutable), 1);
  await remove(mutable);
  assert.equal(await get(mutable), null);
  console.log("PASS D1 without R2 reads large Unicode snapshots, rejects gaps and replaces all cache chunks");

  const now = Date.now(), old = now - 40 * 86400000;
  const keys = [];
  await db.prepare("INSERT INTO targets(id,revision,published) VALUES('default',8,7)").run();
  for (const revision of [1, 2, 7]) {
    const text = JSON.stringify({ sites: [{ name: "V" + revision }] });
    const name = snapshot("default", revision, text);
    keys.push(name);
    await put(name, text);
    await db.prepare("INSERT INTO snapshots(target_id,revision,object_key,etag,created_at) VALUES('default',?,?,?,?)")
      .bind(revision, name, digest(text), old).run();
  }
  const orphan = snapshot("user:old", 1, "{}");
  await put(orphan, "{}");
  await put(cache("expired"), "expired");
  await db.prepare("UPDATE catalog_chunks SET created_at=?").bind(old).run();
  const pending = snapshot("default", 8, "pending");
  await put(pending, "pending");
  await put(cache("recent"), "recent");
  assert.equal(await get(cache("expired")), null, "expired cache is a miss before cleanup");
  assert.equal(await parts(cache("expired")), 1);
  await cleanup(now);
  assert.equal(await parts(cache("expired")), 0);
  const retained = await db.prepare("SELECT revision FROM snapshots WHERE target_id='default' ORDER BY revision").all();
  assert.deepEqual(retained.results.map(r => r.revision), [2, 7]);
  for (const name of [keys[0], orphan, cache("expired")]) assert.equal(await get(name), null);
  assert.equal(JSON.parse(await get(keys[1])).sites[0].name, "V2");
  assert.equal(JSON.parse(await get(keys[2])).sites[0].name, "V7");
  assert.equal(await get(pending), "pending");
  assert.equal(await get(cache("recent")), "recent");
  console.log("PASS cleanup retains current, previous and in-flight snapshots and recent feed cache");
});

await fixture(true, async ({bucket, db, put, get, parts, remove, cleanup}) => {
  const text = JSON.stringify({ sites: [], lives: [], parses: [] });
  const key = snapshot("default", 1, text);
  await put(key, text, { r2: "1" });
  assert.equal(await parts(key), 0);
  assert.equal(await (await bucket.get(key)).text(), text);
  assert.equal(await get(key, { r2: "1" }), text);
  assert.equal(await get(key), text);
  assert.ok(await parts(key) > 0, "read through copies the legacy snapshot into D1");
  assert.equal(await get(key, { unbound: "1" }), text);
  const d1 = cache("d1");
  await put(d1, "D1");
  assert.equal(await bucket.get(d1), null);
  assert.equal(await get(d1, { unbound: "1" }), "D1");
  const r2 = cache("r2");
  await put(r2, "R2", { r2: "1" });
  assert.equal(await get(r2, { r2: "1" }), "R2");
  assert.equal(await get(r2), null, "a backend switch cannot reactivate a stale validator");
  assert.equal(await get(d1, { r2: "1" }), null);
  await remove(r2, { r2: "1" });
  assert.equal(await bucket.get(r2), null);
  const bad = snapshot("default", 2, text);
  await put(bad, "damaged", { r2: "1" });
  assert.equal(await get(bad), null);
  assert.equal(await parts(bad), 0);
  await db.prepare("INSERT INTO snapshots(target_id,revision,object_key,etag,created_at) VALUES('default',1,?,?,?)")
    .bind(key, digest(text), Date.now()).run();
  await cleanup(Date.now() + 2 * 86400000);
  assert.equal(await bucket.get(key), null, "obsolete snapshot removed from bound bucket");
  assert.equal(await parts(key), 0);
  console.log("PASS declared R2 mode, legacy snapshot copy and D1 reads after unbinding the bucket");
});
