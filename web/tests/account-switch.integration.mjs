import assert from "node:assert/strict";
import { pbkdf2Sync, randomBytes } from "node:crypto";
import { fixture } from "./library-harness.mjs";

const lab = await fixture();
try {
  const cookie = "__Host-ct-accounts";
  const origin = "https://fixture.invalid";
  const login = { username: "switch-owner", password: randomBytes(16).toString("hex") };
  const salt = randomBytes(16).toString("hex");
  const hash = "pbkdf2-sha256$100000$"+salt+"$"+pbkdf2Sync(login.password,salt,100000,32,"sha256").toString("hex");
  const owner = await lab.user("admin",login.username);
  await lab.db.prepare("UPDATE users SET password_hash=? WHERE id=?").bind(hash,owner).run();
  const admin = await call({Origin:origin},"auth/login",login);
  const credentials = () => ({ username: crypto.randomUUID(), password: randomBytes(16).toString("hex") });
  async function call(headers, path, body, status = 200) {
    const r = await lab.mf.dispatchFetch(origin+"/api/v2/"+path, {
      method: body ? "POST" : "GET", headers: { ...headers, "Content-Type": "application/json" },
      body: body && JSON.stringify(body),
    });
    const data = await r.json();
    assert.equal(r.status, status, path+" "+(data.error || "unexpected status"));
    const changes = r.headers.getSetCookie();
    if (status >= 400) assert.equal(changes.length, 0);
    const jar = new Map((headers.Cookie || "").split("; ").filter(Boolean).map(p => p.split("=")));
    for (const line of changes) {
      const [key, value] = line.split(";")[0].split("=");
      if (key === cookie && value) {
        assert.match(line, /HttpOnly/i);
        assert.match(line, /Secure/i);
        assert.match(line, /SameSite=Strict/i);
        assert.ok(value.split(".").length <= 4);
      }
      if (value) jar.set(key, value);
      else jar.delete(key);
    }
    return { data, headers: { Origin: origin, Cookie: Array.from(jar, p => p.join("=")).join("; "),
      "X-CSRF-Token": data.csrf || headers["X-CSRF-Token"] } };
  }
  const swap = async (from, target, status = 200) => {
    const result = await call(from.headers,"auth/switch",target,status);
    if (status === 200) {
      assert.ok(!result.data.accessToken && !result.data.refreshToken && result.data.csrf);
      const me = (await call(result.headers,"me")).data;
      assert.equal(result.data.user.id, me.id);
      assert.equal(result.data.user.username, me.username);
      assert.equal(result.data.user.role, me.role);
    }
    return result;
  };
  const member = credentials(), other = credentials();
  const a = { id: owner };
  const b = (await call(admin.headers,"admin/users",member,201)).data;
  const c = (await call(admin.headers,"admin/users",other,201)).data;
  const extra = Array.from({length:5},credentials);
  for (const user of extra) await call(admin.headers,"admin/users",user,201);
  const device = await lab.device(b.id);
  await call({Authorization:"Bearer "+device.token},"auth/switch",a,403);
  await call({...admin.headers,Origin:"https://example.invalid"},"auth/switch",member,403);
  await call({...admin.headers,"X-CSRF-Token":""},"auth/switch",member,403);
  await swap(admin, b, 409);
  await swap(admin, { username: member.username }, 403);
  await swap(admin, { ...b, password: "wrong" }, 400);
  await swap(admin, { username: member.username, password: "wrong" }, 403);
  await call(admin.headers,"admin/users");
  const before = await lab.db.prepare("SELECT refresh_until FROM sessions WHERE user_id=? AND revoked=0").bind(a.id).first();
  const first = await swap(admin, member);
  await call(admin.headers,"me",undefined,401);
  await call(first.headers,"admin/users",undefined,403);
  await call({...first.headers,"X-CloudTV-Account":a.id},"me",undefined,409);
  await call({...first.headers,"X-CloudTV-Account":a.id},"auth/refresh",{},409);
  await call({Authorization:"Bearer "+device.token},"me");
  const unaffiliated = await call({Origin: origin},"auth/login",member);
  const copied = first.headers.Cookie.split("; ").find(v => v.startsWith(cookie+"="));
  await swap(unaffiliated,a,409);
  await swap({headers:{...unaffiliated.headers,Cookie:unaffiliated.headers.Cookie+"; "+copied}},a,409);
  await call({Origin:origin,Cookie:"__Host-ct-refresh="+copied.split("=")[1]},"auth/refresh",{},401);
  const second = await swap(first,other);
  const refreshed = await call(second.headers,"auth/refresh",{});
  const back = await swap(refreshed,a);
  await call(back.headers,"admin/users");
  const after = await lab.db.prepare("SELECT refresh_until FROM sessions WHERE user_id=? AND revoked=0").bind(a.id).first();
  assert.equal(after.refresh_until,before.refresh_until);
  await lab.db.prepare("UPDATE sessions SET refresh_until=0 WHERE user_id=? AND access_until=0").bind(c.id).run();
  await swap(back,c,409);
  await lab.db.prepare("UPDATE users SET session_version=session_version+1 WHERE id=?").bind(b.id).run();
  await swap(back,b,409);
  await call(back.headers,"admin/users");
  const verified = await swap(back,member);
  assert.equal(verified.data.user.role,"vip");
  // Only one of two requests bound to the same current web session can win.
  const results = await Promise.all([1,2].map(() => lab.mf.dispatchFetch(origin+"/api/v2/auth/switch",{
    method:"POST",headers:{...verified.headers,"Content-Type":"application/json"},body:JSON.stringify(a),
  })));
  assert.equal(results.filter(r => r.status === 200).length,1);
  assert.ok(results.some(r => [401,409].includes(r.status)));
  for (const r of results) await r.arrayBuffer();
  const current = await swap(unaffiliated,other,401); // The VIP session predates the password version change.
  assert.ok(!current.data.user);
  const fresh = await call({Origin:origin},"auth/login",member);
  const reentered = await swap(fresh,other);
  const exited = await call(reentered.headers,"auth/logout",{});
  assert.equal(exited.headers.Cookie,"");
  await call(reentered.headers,"me",undefined,401);
  let chain = await call({Origin:origin},"auth/login",other);
  await swap(chain,b,409);
  // Five more successful logins age the first session out of the four slots.
  for (const user of extra) chain = await swap(chain,user);
  await swap(chain,c,409);
  await call(chain.headers,"auth/logout",{});
  console.log("PASS web account switch, role/CSRF/device isolation, rotation, expiry, version, race and logout");
  if (process.argv.includes("--browser")) {
    const { checkSwitch } = await import("./browser-account-switch.mjs");
    await checkSwitch(lab,login,member);
  }
} finally {
  await lab.close();
}
