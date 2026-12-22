import test from "node:test";
import assert from "node:assert/strict";
import { browserSession } from "../admin/src/browser-session.js";

test("two tabs share one rotation; non-idempotent operations run once; account switch stops stale requests", async () => {
  let tail = Promise.resolve(), nonce = 0, expired = false, rotations = 0, writes = 0, identity = 0;
  let state = null;
  const storage = {getItem: () => state, setItem: (_, v) => {state = v}, removeItem: () => {state = null}};
  const locks = {request: (_, opts, cb) => {
    if (opts.mode === "shared") return tail.then(cb);
    const active = tail.then(cb);
    tail = active.catch(() => {});
    return active;
  }};
  const ok = (status, data) => ({status, ok: status < 400, json: async () => data});
  let waiting = 0, unblock;
  const bothExpired = new Promise(resolve => {unblock = resolve});
  const send = async (path, init) => {
    if (path.endsWith("/auth/login")) {nonce++; return ok(200, {csrf: String(nonce)});}
    if (path.endsWith("/auth/refresh")) {rotations++; expired = false; nonce++; return ok(200, {csrf: String(nonce)});}
    if (expired) {
      if (++waiting === 2) unblock();
      await bothExpired;
      return ok(401, {error: "unauthenticated"});
    }
    if (init.method === "POST") {
      if (init.headers["X-CSRF-Token"] !== String(nonce)) return ok(403, {error: "csrf"});
      writes++;
    }
    return ok(200, {username: "synthetic-test"});
  };
  const options = {storage, locks, send, marker: () => String(++identity)};
  const a = browserSession(options), b = browserSession(options);
  await a.request("auth/login", "POST", {});
  await b.startup();
  assert.equal(rotations, 0);
  expired = true;
  await Promise.all([a.request("admin/feeds", "POST", {}), b.request("admin/feeds", "POST", {})]);
  assert.equal(rotations, 1);
  assert.equal(writes, 2);
  await b.request("auth/login", "POST", {});
  await assert.rejects(a.request("admin/feeds", "POST", {}), /会话已在其他页面更改/);
  assert.equal(writes, 2);
});

test("a refreshed cookie visible before storage does not trigger a second rotation", async () => {
  let csrf = "initial", probes = 0, writes = 0;
  const requests = [];
  const session = browserSession({
    storage: {getItem: () => JSON.stringify({identity: "tab", csrf})},
    locks: {request: async (_, opts, work) => {
      const result = await work();
      // The other tab's storage change arrives only after the probe lock.
      if (opts.mode === "exclusive" && probes === 2) csrf = "updated";
      return result;
    }},
    send: async (path, init) => {
      requests.push(path);
      const reply = status => ({status, ok: status === 200, json: async () => ({})});
      if (path === "/api/v2/me") {
        probes++;
        return reply(200);
      }
      assert.equal(path, "/api/v2/admin/feeds");
      if (requests.length === 2) return reply(401);
      assert.equal(init.headers["X-CSRF-Token"], "updated");
      writes++;
      return reply(200);
    },
  });
  await session.startup();
  await session.request("admin/feeds", "POST", {});
  assert.equal(probes, 2);
  assert.equal(writes, 1);
  assert.equal(requests.length, 4);
});
