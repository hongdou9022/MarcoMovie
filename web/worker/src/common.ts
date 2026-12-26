import type { Context } from "hono";
export type Environ = {
  DB: D1Database;
  SNAPSHOTS?: R2Bucket;
  CATALOG_STORAGE?: "d1" | "r2";
  ASSETS: Fetcher;
  JOBS: Queue<Job>;
  PUBLISHER: DurableObjectNamespace;
  STAGE: string;
  LIBRARY_SYNC_ENABLED?: string;
  LIBRARY_PAGE_SECRET?: string;
  LIBRARY_IDENTITY_ENABLED?: string;
  LIBRARY_IDENTITY_ACCOUNTS?: string;
  BOOTSTRAP_SECRET?: string;
  CATALOG_KEY?: string;
  METADATA_KEY?: string;
  DRIVE_KEY?: string;
  UC_TV_CLIENT_ID?: string;
  UC_TV_SIGN_KEY?: string;
};
export type Job = { kind: "fetch" | "publish"; id: string; revision: number };
export type Actor = {
  id: string;
  username: string;
  role: "admin" | "vip";
  session_id: string;
  device_id: string | null;
  kind: string | null;
  mode_revision: number;
  csrf_hash: string;
  family: string;
};
export type AppEnv = {
  Bindings: Environ;
  Variables: { actor: Actor; requestId: string };
};
export type C = Context<AppEnv>;
export class Fault extends Error {
  constructor(
    public status: number,
    public code: string,
  ) {
    super(code);
  }
}
export function fail(status: number, code: string): never {
  throw new Fault(status, code);
}
export function sql(e: Environ, q: string, ...args: any[]) {
  return e.DB.prepare(q).bind(...args);
}
export async function rows(e: Environ, q: string, ...args: any[]) {
  return (await sql(e, q, ...args).all<any>()).results;
}
export async function one(e: Environ, q: string, ...args: any[]) {
  return await sql(e, q, ...args).first<any>();
}
export function textField(v: unknown, max = 128) {
  if (typeof v !== "string" || !v.trim() || v.length > max)
    fail(400, "invalid");
  return v.trim();
}
export function flag(v: unknown) {
  if (typeof v !== "boolean") fail(400, "invalid");
  return +v;
}
export function revision(v: unknown): number {
  if (typeof v !== "number" || !Number.isSafeInteger(v) || v < 0)
    fail(400, "invalid");
  return v;
}
export async function json(c: C, limit = 262144) {
  if (!c.req.header("content-type")?.startsWith("application/json"))
    fail(415, "invalid_content_type");
  const reader = c.req.raw.body?.getReader();
  if (!reader) fail(400, "invalid_json");
  let size = 0;
  const chunks: Uint8Array[] = [];
  while (true) {
    const part = await reader.read();
    if (part.done) break;
    size += part.value.length;
    if (size > limit) {
      await reader.cancel();
      fail(413, "body_too_large");
    }
    chunks.push(part.value);
  }
  const b = new Uint8Array(size);
  let n = 0;
  for (const x of chunks) {
    b.set(x, n);
    n += x.length;
  }
  try {
    const o = JSON.parse(
      new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(b),
    );
    if (o && typeof o === "object" && !Array.isArray(o)) return o;
  } catch {}
  return fail(400, "invalid_json");
}
export const token = () =>
  Array.from(crypto.getRandomValues(new Uint8Array(32)), (v) =>
    v.toString(16).padStart(2, "0"),
  ).join("");
export const digest = async (s: string) =>
  Array.from(
    new Uint8Array(
      await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)),
    ),
    (v) => v.toString(16).padStart(2, "0"),
  ).join("");
export const id = () => crypto.randomUUID();
export async function constant(a: string, b: string) {
  const x = await digest(a),
    y = await digest(b);
  let z = 0;
  for (let i = 0; i < x.length; i++) z |= x.charCodeAt(i) ^ y.charCodeAt(i);
  return z === 0;
}
export const actor = (c: C) => c.get("actor");
export const admin = (c: C) => {
  if (actor(c).role !== "admin") fail(403, "forbidden");
};
export const audit = (e: Environ, u: string, action: string, target: string) =>
  sql(
    e,
    "INSERT INTO audit_events(user_id,action,target_id,result,at) VALUES(?,?,?,'ok',?)",
    u,
    action,
    target,
    Date.now(),
  );
export function noStore(res: Response) {
  res.headers.set("Cache-Control", "private, no-store");
  res.headers.set("Referrer-Policy", "no-referrer");
  res.headers.set("X-Content-Type-Options", "nosniff");
}
