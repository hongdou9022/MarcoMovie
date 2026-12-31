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

test("a delayed read cannot restore the old account, rotate its cookies or sign out the new one", async () => {
  let saved, serial = 0, rotations = 0, invalidations = 0;
  const replies = [], waiting = [];
  const reply = (status,data) => ({ok:status===200,status,json:async()=>data});
  const user = n => ({id:String(n),username:"u"+n});
  const session = browserSession({
    storage:{ getItem:()=>saved, setItem:(_,v)=>{saved=v}, removeItem:()=>{saved=null} },
    locks:{ request:(_,opts,work)=>work() }, marker:()=>String(++serial),
    onSignedOut:()=>invalidations++,
    send:async(path, options)=>{
      if (path.endsWith("/auth/login")) return reply(200,{csrf:"a",user:user(1)});
      if (path.endsWith("/auth/switch")) {
        assert.equal(options.headers["X-CSRF-Token"],"a");
        assert.equal(options.headers["X-CloudTV-Account"],"1");
        return reply(200,{csrf:"b",user:user(2)});
      }
      if (path.endsWith("/auth/refresh")) rotations++;
      assert.ok(path.endsWith("/admin/users"));
      const response = Promise.withResolvers();
      replies.push(response.resolve);
      return response.promise;
    }
  });
  await session.request("auth/login","POST",{});
  for(let i=0;i<3;i++) waiting.push(assert.rejects(session.request("admin/users"), /会话/));
  await session.request("auth/switch","POST",{id:"2"});
  assert.deepEqual(session.recent(),[user(1)]);
  replies[0](reply(200,[user(1)]));
  replies[1](reply(401,{error:"unauthenticated"}));
  replies[2](reply(409,{error:"account_changed"}));
  await Promise.all(waiting);
  assert.equal(rotations+invalidations,0);
  assert.deepEqual(session.recent(),[user(1)]);
});

test("a lost switch reply never replays a login and keeps drafts only for a verified unchanged account",async()=>{
  for(const changed of [false,true]){
    let saved, signedOut=0, posts=0;
    const original={id:"a",username:"first"};
    const session=browserSession({
      storage:{getItem:()=>saved,setItem:(_,v)=>{saved=v},removeItem:()=>{saved=null}},
      locks:{request:(_,opts,work)=>work()}, onSignedOut:()=>signedOut++,
      send:async(path)=>{
        if(path.endsWith("/auth/switch")) {posts++;throw Error("lost");}
        if(path.endsWith("/me")) return changed?
          {ok:false,status:409,json:async()=>({error:"account_changed"})}:
          {ok:true,status:200,json:async()=>original};
        return {ok:true,status:200,json:async()=>({csrf:"initial",user:original})};
      },
    });
    await session.request("auth/login","POST",{});
    await assert.rejects(session.request("auth/switch","POST",{username:"other",password:"synthetic"}),/lost/);
    assert.equal(posts,1);
    assert.equal(signedOut,Number(changed));
    assert.equal(!saved,changed);
  }
});
