import { type Environ, digest, rows, sql } from "./common";

const day = 86_400_000;
const cacheAge = 7 * day;
const snapshotAge = day;
// One JS code unit takes at most 3 UTF-8 bytes. Keep room for SQL bindings
// and never cut a surrogate pair in half.
const partLength = 192 * 1024;

function useBucket(e: Environ) {
  if (e.CATALOG_STORAGE === "r2") {
    if (!e.SNAPSHOTS) throw Error("catalog_bucket_missing");
    return e.SNAPSHOTS;
  }
  if (e.CATALOG_STORAGE && e.CATALOG_STORAGE !== "d1") throw Error("invalid_catalog_storage");
  return null;
}

function splitBody(body: string) {
  const chunks: string[] = [];
  let start = 0;
  do {
    let end = Math.min(start + partLength, body.length);
    const last = body.charCodeAt(end - 1);
    if (end < body.length && last >= 0xd800 && last <= 0xdbff) end--;
    chunks.push(body.slice(start, end));
    start = end;
  } while (start < body.length);
  return chunks;
}

// The entire previous version is replaced in one transaction, including
// trailing chunks when a conditional HTTP response becomes shorter.
function writeChunks(e: Environ, key: string, text: string) {
  const pieces = splitBody(text), now = Date.now();
  return [
    sql(e, "DELETE FROM catalog_chunks WHERE object_key=?", key),
    ...pieces.map((body, part) => sql(e,
      "INSERT INTO catalog_chunks(object_key,part,parts,body,created_at) VALUES(?,?,?,?,?)",
      key, part, pieces.length, body, now)),
  ];
}

async function readChunks(e: Environ, key: string): Promise<string | null> {
  const items = await rows(e,
    "SELECT part,parts,body,created_at FROM catalog_chunks WHERE object_key=? ORDER BY part", key);
  if (!items.length || items.some((r, i) => r.part !== i || r.parts !== items.length)) return null;
  if (key.startsWith("feed-cache/") && items[0].created_at < Date.now() - cacheAge) return null;
  return items.map(r => r.body).join("");
}

async function readBucket(bucket: R2Bucket, key: string): Promise<string | null> {
  const obj = await bucket.get(key);
  if (!obj) return null;
  if (key.startsWith("feed-cache/") &&
      (obj.size > 2100000 || obj.uploaded.getTime() < Date.now() - cacheAge)) {
    await obj.body.cancel();
    return null;
  }
  return obj.text();
}

export async function getObject(e: Environ, key: string): Promise<string | null> {
  const bucket = useBucket(e);
  const body = bucket ? await readBucket(bucket, key) : await readChunks(e, key);
  if (body !== null || !key.startsWith("snapshots/") || !e.SNAPSHOTS) return body;
  // Only immutable snapshots may be copied across backends. Replaying an
  // obsolete feed validator could revive a removed or expired response.
  const legacy = bucket ? await readChunks(e, key) : await readBucket(e.SNAPSHOTS, key);
  if (legacy === null || !key.endsWith("/" + await digest(legacy) + ".json")) return null;
  await putObject(e, key, legacy);
  return legacy;
}

export async function putObject(e: Environ, key: string, body: string) {
  const bucket = useBucket(e);
  if (bucket) {
    await bucket.put(key, body, {
      httpMetadata: key.startsWith("snapshots/")
        ? { contentType: "application/json" } : { cacheControl: "private, no-store" },
    });
  } else {
    await e.DB.batch(writeChunks(e, key, body));
  }
}

export async function removeObject(e: Environ, key: string) {
  const bucket = useBucket(e);
  if (bucket) await bucket.delete(key);
  else await sql(e, "DELETE FROM catalog_chunks WHERE object_key=?", key).run();
}

export async function cleanupObjects(e: Environ, now: number) {
  // Published revisions can skip numbers. Protect both the actual published
  // pointer and its latest predecessor, even with a newer revision pending.
  const [retired] = await e.DB.batch<{object_key: string}>([
    sql(e, `DELETE FROM snapshots WHERE rowid IN (
      SELECT s.rowid FROM snapshots s LEFT JOIN targets t ON t.id=s.target_id
      WHERE s.created_at<? AND (t.id IS NULL OR
        (t.id LIKE 'user:%' AND NOT EXISTS(SELECT 1 FROM users WHERE id=substr(t.id,6))) OR
        (s.revision<>t.published AND s.revision<>t.revision AND
          s.revision IS NOT (SELECT max(p.revision) FROM snapshots p
            WHERE p.target_id=t.id AND p.revision<t.published)))
      ORDER BY s.created_at LIMIT 256) RETURNING object_key`, now - snapshotAge),
    sql(e, `DELETE FROM catalog_chunks WHERE object_key IN (
      SELECT c.object_key FROM catalog_chunks c WHERE part=0 AND created_at<?
        AND object_key GLOB 'snapshots/*'
        AND NOT EXISTS(SELECT 1 FROM snapshots s WHERE s.object_key=c.object_key)
      ORDER BY created_at LIMIT 256)`, now - snapshotAge),
    sql(e, `DELETE FROM catalog_chunks WHERE object_key IN (
      SELECT object_key FROM catalog_chunks WHERE part=0 AND created_at<?
        AND object_key GLOB 'feed-cache/*' ORDER BY created_at LIMIT 256)`, now - cacheAge),
  ]);
  if (e.SNAPSHOTS) {
    const keys = retired.results.map(r => r.object_key).filter(k => k.startsWith("snapshots/"));
    if (keys.length) await e.SNAPSHOTS.delete(keys);
  }
}
