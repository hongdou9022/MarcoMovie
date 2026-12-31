import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";

// Use production assets and real loopback HTTP for both Worker and Go.
// The only controlled response delay is an already-authorized admin read.
export async function checkSwitch(lab, admin, member) {
  const root = await lab.mf.ready;
  assert.equal(root.hostname, "127.0.0.1");
  const browser = await chromium.launch({channel: process.env.CLOUDTV_BROWSER_CHANNEL || "msedge", headless:true});
  const release = Promise.withResolvers();
  try {
    const context = await browser.newContext();
    const errors = [];
    context.on("weberror",() => errors.push("uncaught UI error"));
    await context.route("**/*", route => {
      const {origin,pathname} = new URL(route.request().url());
      if (origin !== root.origin) return route.abort();
      if (pathname.startsWith("/api/")) return route.continue();
      if (pathname !== "/" && !/^\/assets\/[\w.-]+\.(js|css)$/.test(pathname)) return route.abort();
      return route.fulfill({path:fileURLToPath(new URL("../dist/admin"+(pathname==="/" ? "/index.html" : pathname),import.meta.url))});
    });
    context.setDefaultTimeout(9000);
    const p = await context.newPage();
    const button = name => p.getByRole("button",{name,exact:true});
    const modal = p.getByRole("dialog");
    const open = async () => {
      await button("账户菜单").click();
      await button("切换账号").click();
      await modal.waitFor();
    };
    const submit = async (password,code) => {
      await modal.getByLabel("密码").fill(password);
      const [resp] = await Promise.all([
        p.waitForResponse(r=>r.url().endsWith("/auth/switch")),
        button("登录并切换").click(),
      ]);
      assert.equal(resp.status(),code);
    };
    const expectRole = async (adminMode) => {
      await p.locator('[data-page="'+(adminMode?"users":"drives")+'"]').waitFor({state:"attached"});
      assert.equal(await p.locator('[data-page="'+(adminMode?"drives":"users")+'"]').count(),0);
      await p.getByRole("heading",{name:"影视站",exact:true}).waitFor();
      await p.locator('[data-page="sites"]:not(:disabled)').waitFor({state:"attached"});
    };
    await p.goto(root.href);
    await p.getByLabel("用户名").fill(admin.username);
    await p.getByLabel("密码").fill(admin.password);
    await p.locator('[data-action="login"]').click();
    await expectRole(true);
    await p.locator('[data-page="users"]').click();
    await p.getByText(member.username,{exact:true}).waitFor();
    const second = await context.newPage();
    await second.goto(root.href);
    const request = second.waitForRequest(r=>r.url().endsWith("/admin/users"));
    const delayed = Promise.withResolvers();
    await second.route("**/api/v2/admin/users", async route => {
      const reply = await route.fetch().catch(e => { delayed.reject(e); throw e; });
      delayed.resolve(reply.status());
      await release.promise;
      await route.fulfill({response:reply});
    });
    await second.locator('[data-page="users"]').click();
    await request;
    assert.equal(await delayed.promise,200);
    await open();
    await button("登录另一个账号").click();
    await modal.getByLabel("用户名").fill(member.username);
    await submit("wrong",403);
    await modal.getByText(/用户名或密码不正确/).waitFor();
    assert.equal(await modal.getByLabel("密码").inputValue(),"");
    assert.equal(await p.locator('[data-page="users"]').count(),1);
    await submit(member.password,200);
    await expectRole(false);
    await second.locator('[data-action="login"]').waitFor();
    assert.ok(await second.locator('[data-action="login"]').isEnabled(),"stale admin read must not block re-login");
    const reply = second.waitForResponse(r=>r.url().endsWith("/admin/users"));
    release.resolve();
    await reply;
    await second.waitForLoadState("networkidle");
    assert.equal(await second.locator('[data-page]').count(),0);
    assert.equal(await p.locator("body").innerText().then(s=>s.includes(admin.username)),false);
    await second.close();
    const readable = await p.evaluate(()=> JSON.stringify([localStorage,sessionStorage,document.cookie]));
    assert.ok(!readable.includes(member.password) && !readable.includes(admin.password));
    for (const ck of await context.cookies(root.href)) {
      assert.ok(ck.httpOnly && ck.secure && !readable.includes(ck.value));
    }
    await p.reload();
    await expectRole(false);
    await open();
    // Expire only the browser's access cookie. Rotation must retain the switch proof.
    await context.clearCookies({name:"__Host-ct-session"});
    const [renewed] = await Promise.all([
      p.waitForResponse(r=>r.url().endsWith("/auth/refresh")),
      modal.getByRole("button",{name:new RegExp(admin.username)}).click(),
    ]);
    assert.equal(renewed.status(),200);
    await expectRole(true);
    // Invalidate only this synthetic member's parked session.
    const change=await lab.db.prepare("UPDATE sessions SET revoked=1 WHERE user_id=(SELECT id FROM users WHERE username=?) AND revoked=0 AND device_id IS NULL AND access_until=0")
      .bind(member.username).run();
    assert.ok(change.meta.changes>=1);
    await p.setViewportSize({width:360,height:720});
    await open();
    await modal.locator('[data-action="switch-recent"]').click();
    await modal.getByText(/需要重新登录/).waitFor();
    assert.equal(await modal.getByLabel("用户名").inputValue(),member.username);
    assert.equal(await modal.evaluate(el=>el.scrollWidth<=el.clientWidth),true);
    await submit(member.password,200);
    await expectRole(false);
    await button("账户菜单").click();
    await button("退出登录").click();
    await p.locator('[data-action="login"]').waitFor();
    assert.equal(await p.evaluate(()=>localStorage.getItem("cloudtv:web-session:v1")===null),true);
    assert.equal((await context.cookies(root.href)).filter(c=>c.name.startsWith("__Host-ct")).length,0);
    await p.reload();
    await p.locator('[data-action="login"]').waitFor();
    // An externally revoked current identity cannot switch or refresh.
    await p.getByLabel("用户名").fill(member.username);
    await p.getByLabel("密码").fill(member.password);
    await p.locator('[data-action="login"]').click();
    await expectRole(false);
    await open();
    assert.equal(await modal.locator('[data-action="switch-recent"]').count(),0);
    await button("登录另一个账号").click();
    await modal.getByLabel("用户名").fill(admin.username);
    await lab.db.prepare("UPDATE users SET enabled=0 WHERE username=?").bind(member.username).run();
    await submit(admin.password,401);
    await p.locator('[data-action="login"]:not(:disabled)').waitFor();
    assert.equal(await p.locator('[data-page]').count(),0);
    assert.deepEqual(errors,[]);
    console.log("PASS Edge production UI: two tabs, late admin response, wrong login, refresh, direct switch, revoked fallback, 360px and logout");
  } finally {
    release.resolve();
    await browser.close();
  }
}
