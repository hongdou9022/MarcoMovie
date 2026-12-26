import { Miniflare } from "miniflare";
import { build } from "esbuild";
import { readFile, readdir } from "node:fs/promises";
import { randomBytes, createHash } from "node:crypto";
import assert from "node:assert/strict";

// The in-memory Miniflare database is isolated from Wrangler's local state.
const bundle = (await build({
  entryPoints: ["worker/src/index.ts"], write: false, bundle: true, format: "esm",
  platform: "browser", external: ["cloudflare:workers"],
})).outputFiles[0].text;
const bootstrap = randomBytes(32).toString("hex");
const password = "fixture-" + randomBytes(12).toString("hex");
const mf = new Miniflare({
  modules: true, script: bundle, compatibilityDate: "2025-11-01",
  d1Databases: ["DB"], serviceBindings: { ASSETS: () => new Response("") },
  bindings: { STAGE: "local", BOOTSTRAP_SECRET: bootstrap },
});
const db = await mf.getD1Database("DB");
const hash = s => createHash("sha256").update(s).digest("hex");
let checks = 0;
async function api(path, body, bearer, status = 200, method = "POST") {
  const res = await mf.dispatchFetch("https://fixture.invalid/api/v2/" + path, {
    method,
    headers: { "Content-Type": "application/json", ...(bearer ? { Authorization: "Bearer " + bearer } : {}) },
    body: JSON.stringify(body),
  });
  const data = await res.json();
  assert.equal(res.status, status, path + " returned " + res.status + " " + (data.error || ""));
  assert.equal(res.headers.get("Cache-Control"), "private, no-store");
  checks++;
  return data;
}
async function me(bearer, status = 200) {
  const res = await mf.dispatchFetch("https://fixture.invalid/api/v2/me", {
    headers: { Authorization: "Bearer " + bearer },
  });
  assert.equal(res.status, status);
  checks++;
  return await res.json();
}
const login = async (username, clientKind, installationId) =>
  api("auth/login", { username, password, clientKind, installationId });
const start = async installationId => api("auth/tv/start", { installationId });
const approve = async (t, token, status = 200) => api("auth/tv/approve", { ticket: t.ticket }, token, status);
const exchange = async (t, status = 200) => api("auth/tv/exchange", { ticket: t.ticket, secret: t.secret }, null, status);
try {
  for (const name of (await readdir("migrations")).filter(n => /^\d{4}_.+\.sql$/.test(n)).sort()) {
    const migration = await readFile("migrations/" + name, "utf8");
    await db.exec(migration.split(/\r?\n/).filter(x => x.trim() && !x.trim().startsWith("--")).join("\n"));
  }
  const boot = await mf.dispatchFetch("https://fixture.invalid/api/v2/bootstrap", {
    method: "POST", headers: { "Content-Type": "application/json", Authorization: "Bearer " + bootstrap },
    body: JSON.stringify({ username: "owner", password }),
  });
  assert.equal(boot.status, 201);
  const phone = await login("owner", "android_phone", "phone-1");
  const oldTv = await login("owner", "android_tv", "existing-tv");
  const owner = (await me(phone.accessToken)).id;
  const ticket = await start("new-tv");
  assert.match(ticket.ticket, /^[a-f0-9]{64}$/);
  assert.match(ticket.secret, /^[a-f0-9]{64}$/);
  assert.ok(ticket.expiresAt > Date.now() && ticket.expiresAt < Date.now() + 300000);
  const stored = await db.prepare("SELECT * FROM tv_login_tickets WHERE ticket_hash=?").bind(hash(ticket.ticket)).first();
  assert.equal(stored.secret_hash, hash(ticket.secret));
  assert.equal(JSON.stringify(stored).includes(ticket.ticket), false);
  assert.equal(JSON.stringify(stored).includes(ticket.secret), false);
  assert.deepEqual(await exchange(ticket, 202), { status: "pending" });
  await exchange({ ...ticket, secret: "0".repeat(64) }, 410);
  await approve(ticket, null, 401);
  await approve(ticket, oldTv.accessToken, 403);
  await approve(ticket, phone.accessToken);
  await approve(ticket, phone.accessToken, 410);

  // Concurrent exchanges must create exactly one independent TV session.
  const responses = await Promise.all(Array.from({ length: 6 }, async () => {
    const r = await mf.dispatchFetch("https://fixture.invalid/api/v2/auth/tv/exchange", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(ticket),
    });
    return { status: r.status, data: await r.json() };
  }));
  assert.equal(responses.filter(r => r.status === 200).length, 1);
  assert.equal(responses.filter(r => r.status === 410).length, 5);
  const tv = responses.find(r => r.status === 200).data;
  assert.equal(tv.user.id, owner);
  assert.notEqual(tv.deviceId, phone.deviceId);
  assert.equal((await me(tv.accessToken)).kind, "android_tv");
  assert.equal((await me(phone.accessToken)).kind, "android_phone");
  await me(oldTv.accessToken);
  await exchange(ticket, 410);
  const n = await db.prepare("SELECT COUNT(*) AS n FROM sessions WHERE device_id=?").bind(tv.deviceId).first();
  assert.equal(n.n, 1);

  // A new grant for an existing TV reuses the device, never the session family.
  const existing = await start("existing-tv");
  await approve(existing, phone.accessToken);
  const relogin = await exchange(existing);
  assert.equal(relogin.deviceId, oldTv.deviceId);
  assert.notEqual(relogin.accessToken, oldTv.accessToken);
  await me(oldTv.accessToken);

  // Account identity comes only from the approving session, even when the
  // installation id is shared with a TV belonging to another account.
  await api("admin/users", { username: "viewer", role: "vip", password }, phone.accessToken, 201);
  const viewer = await login("viewer", "android_phone", "viewer-phone");
  const viewerTicket = await start("existing-tv");
  await approve(viewerTicket, viewer.accessToken);
  const viewerTv = await exchange(viewerTicket);
  assert.equal(viewerTv.user.username, "viewer");
  assert.notEqual(viewerTv.deviceId, oldTv.deviceId);
  assert.notEqual((await me(viewerTv.accessToken)).id, owner);
  await me(oldTv.accessToken);

  // Refresh rotates a session within the same family, so a pending
  // approval remains valid while logout and revocation still invalidate it.
  const tablet = await login("owner", "android_pad", "tablet-rotate");
  const rotatedTicket = await start("tv-after-refresh");
  await approve(rotatedTicket, tablet.accessToken);
  const rotated = await api("auth/refresh", { refreshToken: tablet.refreshToken });
  await me(tablet.accessToken, 401);
  await me(rotated.accessToken);
  assert.equal((await exchange(rotatedTicket)).user.id, owner);

  // Approval becomes unusable when the approving device logs out.
  const loggedOut = await start("tv-after-logout");
  await approve(loggedOut, phone.accessToken);
  await api("auth/logout", {}, phone.accessToken);
  await exchange(loggedOut, 410);
  const phone2 = await login("owner", "android_phone", "phone-2");
  const revoked = await start("tv-after-revoke");
  await approve(revoked, phone2.accessToken);
  await api("me/devices/" + phone2.deviceId, {}, tv.accessToken, 200, "DELETE");
  await exchange(revoked, 410);

  // Expiry, target revocation and account version changes all fail closed.
  const phone3 = await login("owner", "android_pad", "pad-1");
  const expired = await start("expired-tv");
  await db.prepare("UPDATE tv_login_tickets SET expires_at=0 WHERE ticket_hash=?").bind(hash(expired.ticket)).run();
  await approve(expired, phone3.accessToken, 410);
  await exchange(expired, 410);
  const blocked = await start("existing-tv");
  await approve(blocked, phone3.accessToken);
  await api("me/devices/" + oldTv.deviceId, {}, tv.accessToken, 200, "DELETE");
  await exchange(blocked, 410);
  const changed = await start("tv-after-password");
  await approve(changed, phone3.accessToken);
  await db.prepare("UPDATE users SET session_version=session_version+1 WHERE id=?").bind(owner).run();
  await exchange(changed, 410);
  await me(phone3.accessToken, 401);
  // A malformed ticket never grants access and ticket creation is limited.
  await api("auth/tv/exchange", { ticket: "abc", secret: "0".repeat(64) }, null, 400);
  let limited = false;
  for (let i = 0; i < 21; i++) {
    const r = await mf.dispatchFetch("https://fixture.invalid/api/v2/auth/tv/start", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ installationId: "rate-test" }),
    });
    if (r.status === 429) { limited = true; break; }
    assert.equal(r.status, 200);
  }
  assert.equal(limited, true);
  console.log("PASS TV QR login, one-time concurrent exchange, independent sessions, expiry and revocation (" + checks + " requests)");
} finally {
  await mf.dispose();
}
