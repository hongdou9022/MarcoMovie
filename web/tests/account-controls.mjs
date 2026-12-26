import { authHeaders, webLogin } from "./web-auth.mjs";
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { readFile } from "node:fs/promises";
import { Miniflare } from "miniflare";

export async function checkAccountControls({bundle, check}) {
  const secret = randomBytes(32).toString("hex");
  const pw = randomBytes(4).toString("hex").slice(0,7);
  const next = "r" + randomBytes(3).toString("hex");
  const short = pw.slice(1);
  const tooLong = randomBytes(129).toString("hex").slice(0,257);
  const mf = new Miniflare({
    modules: true, script: bundle, compatibilityDate: "2025-11-01",
    d1Databases: ["DB"], bindings: { STAGE: "local", BOOTSTRAP_SECRET: secret },
  });
  async function call(path, method = "GET", body, token) {
    const r = await mf.dispatchFetch("http://localhost/api/v2/" + path, {
      method,
      headers: { ...authHeaders(token),
        ...(body !== undefined ? {"Content-Type":"application/json"} : {}) },
      ...(body !== undefined ? {body:JSON.stringify(body)} : {}),
    });
    return {status:r.status, body:await r.json()};
  }
  async function rejectsPassword(path, body, token) {
    const rejected = await call(path, "POST", body, token);
    assert.equal(rejected.status,400);
    assert.equal(rejected.body.error,"password_policy");
  }
  try {
    const db = await mf.getD1Database("DB");
    for (const name of ["0001_cloudtv", "0002_danmu", "0003_mode_guard", "0004_run_observability"])
      await db.exec(await readFile(`migrations/${name}.sql`, "utf8"));
    const migration = await readFile("migrations/0005_single_admin.sql", "utf8");
    const add = (id, enabled) => db.prepare("INSERT INTO users(id,username,role,enabled,password_hash,created_at) VALUES(?,?,'admin',?,'fixture',0)")
      .bind(id,id,enabled).run();
    await add("historic_active",1);
    await add("historic_disabled",0);
    await assert.rejects(db.exec(migration), /unique/i);
    assert.equal((await db.prepare("SELECT count(*) AS n FROM users").first()).n,2);
    check(true, "legacy multiple admins block migration without changing accounts");
    await db.exec("DROP TRIGGER protect_admin_delete;");
    await db.exec("DELETE FROM users;"); // remove synthetic fixture only
    await db.exec(migration);
    assert.deepEqual((await call("bootstrap/status")).body,{initialized:false});
    assert.equal((await call("bootstrap","POST",{username:"intruder",password:pw})).status,403);
    await rejectsPassword("bootstrap",{username:"too_short",password:short},secret);
    assert.equal((await call("bootstrap/status")).body.initialized,false);
    const concurrent = await Promise.all(["one","two"].map(username =>
      call("bootstrap","POST",{username,password:pw},secret)));
    assert.deepEqual(concurrent.map(r=>r.status).sort(),[201,409]);
    assert.deepEqual((await call("bootstrap/status")).body,{initialized:true});
    assert.equal((await db.prepare("SELECT count(*) AS n FROM users WHERE role='admin'").first()).n,1);
    check(true, "anonymous status is boolean-only; authorized concurrent init creates one administrator");
    const admin = concurrent.find(r=>r.status===201).body.id;
    const name = concurrent[0].status === 201 ? "one" : "two";
    const login = (username,password=pw) => call("auth/login","POST",
      {username,password,clientKind:"windows",installationId:"synthetic-"+username});
    const browser = password => webLogin(mf, { username:name, password }, "http://localhost");
    const adminAuth = await browser(pw);
    await rejectsPassword("admin/users",{username:"member",password:short},adminAuth);
    await rejectsPassword("admin/users",{username:"member",password:tooLong},adminAuth);
    const user = (await call("admin/users","POST",{username:"member",password:pw},adminAuth)).body.id;
    const loginA = (await login("member")).body;
    assert.equal((await call("admin/users","POST",{username:"admin2",password:pw,role:"admin"},adminAuth)).status,400);
    assert.equal((await call("admin/users/"+user,"PATCH",{role:"admin"},adminAuth)).status,400);
    assert.equal((await call("admin/users/"+admin,"DELETE",undefined,adminAuth)).status,403);
    assert.equal((await call("admin/users/"+admin+"/password","POST",{newPassword:next},adminAuth)).status,403);
    assert.equal((await call("admin/users/"+user+"/password","POST",{newPassword:next},loginA.accessToken)).status,403);
    check(true, "admin immutable; member cannot escalate or use reset");
    await rejectsPassword("admin/users/"+user+"/password",{newPassword:short},adminAuth);
    assert.equal((await call("me","GET",undefined,loginA.accessToken)).status,200);
    assert.equal((await call("admin/users/"+user+"/password","POST",{newPassword:next},adminAuth)).status,200);
    assert.equal((await call("me","GET",undefined,loginA.accessToken)).status,401);
    assert.equal((await call("auth/refresh","POST",{refreshToken:loginA.refreshToken})).status,401);
    assert.equal((await login("member")).status,401);
    assert.equal((await login("member",next)).status,200);
    assert.equal((await call("me","GET",undefined,adminAuth)).status,200);
    check(true, "admin resets only VIP; old password and sessions gone; administrator session remains active");
    const change = newPassword => ({currentPassword:pw,newPassword});
    await rejectsPassword("me/password",change(short),adminAuth);
    assert.equal((await call("me/password","POST",change(next),adminAuth)).status,200);
    const renewed = await browser(next);
    const longest = tooLong.slice(0,256);
    assert.equal((await call("me/password","POST",{currentPassword:next,newPassword:longest},renewed)).status,200);
    await browser(longest);
    check(true,"Password policy accepts 7 and rejects 6 for setup, member creation, reset and self-change; upper limit remains 256");
  } finally {
    await mf.dispose();
  }
}
