import assert from "node:assert/strict";
import { mkdir, readFile } from "node:fs/promises";
import { randomUUID } from "node:crypto";
import { checkBrowserRotation } from "./browser-rotation.mjs";

const artifact = "artifacts/browser";
const nav = (page, name) => page.locator('[data-page="'+name+'"]');
const btn = (where, name) => where.getByRole("button", { name, exact: typeof name === "string" }).first();
const heading = (page, name) => page.getByRole("heading",{name,exact: typeof name==="string"}).first();
const field = (where, name) => where.getByLabel(typeof name==="string" ? new RegExp("^"+name) : name).first();
const item = (page, name) => page.getByRole("row").filter({has:page.getByText(name,{exact:true})}).first();
async function checkNewPasswords(form) {
  const fields = form.locator('input[autocomplete="new-password"]');
  assert.deepEqual(await fields.evaluateAll(xs=>xs.map(x=>[x.minLength,x.maxLength])), [[7,256],[7,256]]);
}
const endpoint = (p, path, method, act) => Promise.all([
  p.waitForResponse(r => new URL(r.url()).pathname === "/api/v2/"+path && r.request().method()===method),
  act(),
]).then(([r]) => r);
const foreign = [];
function watch(page, root) {
  const errors = [];
  page.on("request", r => {
    const url=new URL(r.url());
    if ((url.protocol==="http:"||url.protocol==="https:") && url.origin!==root.origin) foreign.push(url.origin);
  });
  page.on("pageerror", e => errors.push(e.message));
  return errors;
}
async function go(page,key,name) {
  await nav(page,key).click();
  await heading(page,name).waitFor();
}
async function logIn(page,name,pass) {
  await field(page,"用户名").fill(name);
  await field(page,"密码").fill(pass);
  const r=await endpoint(page,"auth/login","POST",() => page.locator('[data-action="login"]').click());
  assert.equal(r.status(),200);
  await heading(page,"影视站").waitFor();
}
async function logOut(page) {
  await btn(page,"账户菜单").click();
  const r=await endpoint(page,"auth/logout","POST",()=>btn(page,/退出/).click());
  assert.equal(r.status(),200);
  await page.locator('[data-action="login"]').waitFor();
}
async function shot(page,name) {
  await page.screenshot({path:artifact+"/"+name+".png",animations:"disabled"});
}
async function selectChoice(where,name,positive) {
  const e=field(where,name);
  const values=await e.locator("option").evaluateAll(xs=>xs.map(x=>({l:x.textContent.trim(),v:x.value})));
  const found=values.find(x=>positive.test(x.l) || positive.test(x.v));
  assert.ok(found,"choice "+String(positive)+" in "+JSON.stringify(values));
  await e.selectOption(found.v);
}
async function installUI({browser,makeFixture,applyMigrations,bootstrap,pw,check}) {
  const setup=makeFixture();
  try {
    const home=await setup.ready,db=await setup.getD1Database("DB");
    await applyMigrations(db);
    const context=await browser.newContext({viewport:{width:1440,height:980}});
    try {
      const p=await context.newPage(),errors=watch(p,home); p.setDefaultTimeout(8500);
      await p.goto(home.href);
      const action=p.locator('[data-action="bootstrap"]');
      await action.waitFor();
      await checkNewPasswords(p);
      assert.equal(await p.locator('[data-page]:visible').count(),0,"empty installation cannot reach admin navigation");
      await shot(p,"cloudtv-web-first-run");
      const enter=async(secret) => {
        await field(p,"管理员账号").fill("first_local_admin");
        await field(p,"安装密钥").fill(secret);
        await field(p,"新密码").fill(pw);
        await field(p,"确认新密码").fill(pw);
        return endpoint(p,"bootstrap","POST",()=>action.click());
      };
      assert.equal((await enter("invalid-synthetic-install-key")).status(),403);
      assert.equal((await db.prepare("SELECT COUNT(*) AS n FROM users").first()).n,0);
      await action.waitFor();
      assert.equal((await enter(bootstrap)).status(),201);
      await p.locator('[data-action="login"]').waitFor();
      assert.equal(await field(p,"密码").getAttribute("minlength"),null);
      assert.equal(await action.count(),0);
      await logIn(p,"first_local_admin",pw);
      assert.equal((await db.prepare("SELECT COUNT(*) AS n FROM users WHERE role='admin'").first()).n,1);
      assert.deepEqual(errors,[]);
      check(true,"Edge initial setup requires install key and creates the only admin; sign-in takes over");
    } finally { await context.close(); }
  } finally { await setup.dispose(); }
}
function media(name,i) { return JSON.stringify({key:"browser-list-"+i,name,type:1,api:"https://media.example.invalid/gallery/"+i}); }
export async function checkProductionBrowser({browser,makeFixture,applyMigrations,db,root,call,check,pw,bootstrap,admin,seedFixture,swapFixture}) {
  await mkdir(artifact,{recursive:true});
  await installUI({browser,makeFixture,applyMigrations,bootstrap,pw,check});
  const context=await browser.newContext({viewport:{width:1440,height:980},colorScheme:"light"});
  try {
    const page=await context.newPage(),errors=watch(page,root); page.setDefaultTimeout(8500);
    // Add synthetic site rows directly to the local fixture, not to remote data.
    const longRows=Array.from({length:92},(_,i)=>{
      const n=(i+1).toString().padStart(3,"0"), name="演示影视站 "+n;
      return db.prepare("INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES(?,'sites',?,?,?,1,?)")
        .bind("web-long-"+n,"web-long-"+n,name,media(name,n),i);
    });
    await db.batch(longRows);
    await page.goto(root.href);
    await logIn(page,"admin_test",pw);
    await item(page,"演示影视站 001").waitFor();
    assert.equal(await nav(page,"drives").count(),0);
    assert.equal(await nav(page,"devices").count(),0);
    assert.equal(await nav(page,"metadata").count(),1);
    assert.ok(!(await page.locator("body").innerText()).match(/我的订阅|复制订阅链接|二维码|首页搜索|站长默认/));
    await shot(page,"cloudtv-web-desktop");
    await page.locator('[data-action="theme"]').click();
    assert.ok((await page.evaluate(()=>getComputedStyle(document.documentElement).colorScheme))==="dark" ||
      await page.locator('[data-theme="dark"],[data-tone="dark"]').count(),"theme sets dark mode");
    await shot(page,"cloudtv-web-dark");
    await go(page,"users","用户管理");
    await page.getByText("B_test",{exact:true}).waitFor();
    assert.equal(await page.getByRole("button",{name:/提权|升格/}).count(),0);
    await shot(page,"cloudtv-web-users");
    // Prepare a published snapshot in the isolated test database.
    assert.equal((await call("/api/v2/me/subscription/generate","POST",{},admin)).status,200);
    const previewResponse=await endpoint(page,"me/subscription/config","GET",()=>go(page,"preview","订阅预览"));
    assert.equal(previewResponse.status(),200);
    await btn(page,"原始 JSON").click();
    const config = JSON.parse(await page.locator(".snapshot-json").innerText());
    assert.ok(Array.isArray(config.sites));
    assert.deepEqual(config,await previewResponse.json());
    await btn(page,"线路列表").click();
    await page.getByRole("searchbox",{name:"搜索订阅线路"}).fill("synthetic-no-match");
    assert.equal(await page.locator("tbody tr td.empty").count(),1);
    await btn(page,"刷新预览").click();
    assert.equal(await nav(page,"sites").count(),1);
    const metadata=await endpoint(page,"me/media-settings","GET",()=>go(page,"metadata","影视元数据"));
    assert.equal(metadata.status(),200);
    for(const [key,name] of [["feeds","采集来源"],["submission_lines","托管线路"],["custom_lines","自定义线路"],["jobs","任务记录"]]){
      await go(page,key==="submission_lines"?"subscription_lines":key,name);
      await page.getByRole("main").waitFor();
      assert.ok(!(await page.locator("body").innerText()).match(/我的订阅|复制订阅链接|首页搜索|站长默认/));
    }
    await go(page,"users","用户管理");
    await page.getByText("B_test",{exact:true}).waitFor();
    check(true,"Edge admin navigation includes shared metadata, preview and user management, without device or drive settings");
    await checkBrowserRotation({page,root,db,check});
    await go(page,"sites","影视站");
    const row79=item(page,"演示影视站 079"), row80=item(page,"演示影视站 080");
    await row79.getByRole("checkbox").first().check();
    await row80.getByRole("checkbox").first().check();
    const batch=page.locator('[data-action="batch"]');
    await batch.waitFor();
    assert.match(await page.locator(".selection-bar").innerText(),/已选\s*2/);
    const offset=await page.evaluate(()=>scrollY), pos=await batch.boundingBox();
    assert.ok(offset>1000 && pos && pos.y>=0 && pos.y<130,JSON.stringify({offset,pos}));
    await shot(page,"cloudtv-web-long-list");
    await batch.click();
    const d=page.getByRole("dialog");await d.waitFor();
    assert.match(await d.innerText(),/已选\s*2/);
    await field(d,"修改启用").check();
    await selectChoice(d,"批量启用状态",/^(关闭|停用|off|false)$/);
    const changed=await endpoint(page,"admin/catalog/batch","PATCH",()=>btn(d,/应用修改|确认应用/).click());
    assert.equal(changed.status(),200);
    await d.waitFor({state:"hidden"});
    const cat=(await call("/api/v2/catalog","GET",undefined,admin)).b;
    assert.deepEqual(["078","079","080"].map(n=>cat.items.find(i=>i.id==="web-long-"+n).enabled),[true,false,false]);
    check(true,"Edge actual long list: sticky batch control edits just rows 79 and 80");
    const mobile=await context.newPage(),mErrors=watch(mobile,root); mobile.setDefaultTimeout(8500);
    await mobile.setViewportSize({width:390,height:820});
    await mobile.goto(root.href);
    await heading(mobile,"影视站").waitFor();
    assert.ok(await mobile.locator('[data-theme="dark"],[data-tone="dark"]').count() ||
      await mobile.evaluate(()=>getComputedStyle(document.documentElement).colorScheme==="dark"));
    await item(mobile,"演示影视站 079").getByRole("checkbox").first().check();
    const mBatch=mobile.locator('[data-action="batch"]');
    const mPos=await mBatch.boundingBox();
    assert.ok(mPos && mPos.y>=0 && mPos.y<125 && mPos.x+mPos.width<=391);
    assert.ok((await mobile.locator(".selection-bar").boundingBox()).height<=85);
    assert.ok(await mobile.evaluate(()=>scrollY)>1000);
    await shot(mobile,"cloudtv-web-mobile");
    assert.deepEqual(mErrors,[]);
    await mobile.close();
    check(true,"Edge 390x820 reaches selected batch bar down the real table; persisted theme");
    await page.evaluate(()=>scrollTo(0,0));
    await btn(page,/批量导入/).click();
    const imported=page.getByRole("dialog");
    await field(imported,"影视站 JSON").fill(JSON.stringify({sites:[
      {name:"浏览器导入",type:1,api:"https://media.example.invalid/web-import"},
      {name:"同地址重复",type:1,api:"https://media.example.invalid/web-import"},
      {name:"不合规示例",type:1,api:"ftp://media.example.invalid/fake"}
    ]}));
    const preview=await endpoint(page,"admin/sites/import","POST",()=>btn(imported,"预览导入").click());
    const prev=await preview.json();assert.equal(preview.status(),200);assert.equal(prev.created,0);
    assert.deepEqual(prev.results.map(r=>r.status),["ready","duplicate","invalid"]);
    const written=await endpoint(page,"admin/sites/import","POST",()=>btn(imported,/确认导入/).click());
    assert.equal((await written.json()).created,1);
    await item(page,"浏览器导入").waitFor();
    check(true,"Edge bulk import previews duplicated/invalid items and writes only the valid site");
    await go(page,"feeds","采集来源");
    seedFixture();
    await btn(page,/新增采集来源|添加采集来源|添加来源/).click();
    const feedForm=page.getByRole("dialog");
    await field(feedForm,"名称").fill("浏览器验收来源");
    const feedUrl=field(feedForm,"采集地址");
    await feedUrl.fill("https://cms.example.invalid/download");
    const rejected=await endpoint(page,"admin/feeds/preview","POST",()=>btn(feedForm,"筛选试算").click());
    assert.equal(rejected.status(),422);
    await feedForm.getByText(/来源返回了网页/).waitFor();
    await feedUrl.fill("https://cms.example.invalid/mixed-rules");
    await field(feedForm,"白名单").fill("电影");
    await field(feedForm,"黑名单").fill("禁");
    await field(feedForm,"直播白名单").fill("新闻");
    await field(feedForm,"直播黑名单").fill("禁");
    const runDraft=action=>endpoint(page,"admin/feeds/preview","POST",action);
    await runDraft(()=>btn(feedForm,"筛选试算").click());
    const results=feedForm.locator(".feed-results");
    await results.getByText("保留线路 · 电影",{exact:true}).waitFor();
    await results.getByText("保留直播源 · 新闻",{exact:true}).waitFor();
    for(const [kind,name] of [["线路","禁Ａ"],["直播源","禁Ｂ"]]){
      await results.getByText(new RegExp("查看排除的"+kind)).click();
      const response=await runDraft(()=>btn(results,"指定采集 "+name).click());
      assert.equal(response.status(),200);
      await results.getByText(new RegExp("保留"+kind+" · .*、"+name+"$")).waitFor();
    }
    assert.equal(await field(feedForm,"指定采集").inputValue(),"禁Ａ");
    assert.equal(await field(feedForm,"直播指定采集").inputValue(),"禁Ｂ");
    assert.equal(await results.getByRole("button",{name:/指定采集 .*私密/}).count(),0);
    check(true,"Edge separates VOD and live results and one-click pins excluded names in each list");
    for(const label of ["白名单","黑名单","指定采集","直播白名单","直播黑名单","直播指定采集"])
      await field(feedForm,label).fill("");
    await feedUrl.fill("http://仓库.example.invalid:25252/测试路径");
    const computed=await endpoint(page,"admin/feeds/preview","POST",()=>btn(feedForm,"筛选试算").click());
    assert.equal(computed.status(),200);
    await feedForm.getByText(/保留线路 · 首轮采集线路/).waitFor();
    await field(feedForm,"白名单").fill("首轮");
    assert.equal(await feedForm.getByText(/保留线路 · 首轮采集线路/).count(),0);
    await field(feedForm,"白名单").fill("");
    check(true,"Edge tests TVBox before saving, explains HTML and discards stale previews");
    const created=await endpoint(page,"admin/feeds","POST",()=>btn(feedForm,/保存|创建/).click());
    const fData=await created.json();
    assert.ok(created.ok() && fData.id && fData.runId);
    const fRow=item(page,"浏览器验收来源");
    await fRow.getByText(/更新完成|更新成功/).first().waitFor({timeout:20000});
    swapFixture();
    const update=await endpoint(page,"admin/feeds/"+fData.id+"/refresh","POST",()=>btn(fRow,"立即更新").click());
    assert.equal(update.status(),202);
    await fRow.getByText(/新增\s*1/).first().waitFor({timeout:20000});
    await btn(fRow,"编辑").click();
    await field(feedForm,"直播白名单").fill("新闻");
    await field(feedForm,"直播黑名单").fill("回放");
    await field(feedForm,"直播指定采集").fill("综合直播");
    await field(feedForm,"指定采集").fill("首轮采集线路");
    const updateRules=await endpoint(page,"admin/feeds/"+fData.id,"PATCH",()=>btn(feedForm,"保存").click());
    assert.equal(updateRules.status(),200);
    await fRow.getByText(/其中指定 1 条/).first().waitFor({timeout:20000});
    await btn(fRow,"编辑").click();
    for(const [k,v] of [["直播白名单","新闻"],["直播黑名单","回放"],["直播指定采集","综合直播"],["指定采集","首轮采集线路"]])
      assert.equal(await field(feedForm,k).inputValue(),v);
    await btn(feedForm,"取消").click();
    check(true,"Edge saved pins and independent live filters survive reopening the feed");
    await go(page,"subscription_lines","托管线路");
    await item(page,"更新线路验收").waitFor();
    assert.equal(await page.getByRole("button",{name:/新增|编辑|删除/}).count(),0);
    check(true,"Edge source saves then queues, manual refresh reports exactly one new managed line, managed content remains read-only");
    await go(page,"backup","数据导入导出");
    const exportBackup=async()=>{
      const [download]=await Promise.all([page.waitForEvent("download"),btn(page,"导出备份").click()]);
      const file=await readFile(await download.path());
      return { name:download.suggestedFilename(),mimeType:"application/json",buffer:file };
    };
    const backupKey=randomUUID(), picker=page.locator('.backup-picker input[type="file"]');
    assert.equal(await field(page,"使用密码加密").isChecked(),true);
    await field(page,"备份密码").fill(backupKey);
    await field(page,"确认备份密码").fill(backupKey);
    const encrypted=await exportBackup();
    assert.equal(JSON.parse(encrypted.buffer).format,"cloudtv.encrypted");
    assert.ok(!encrypted.buffer.includes("浏览器验收来源") && !encrypted.buffer.includes(backupKey));
    await picker.setInputFiles(encrypted);
    await field(page,"解密密码").fill("wrong-backup-password");
    await btn(page,"预览导入").click();
    await page.getByText(/无法解密/).waitFor();
    await field(page,"解密密码").fill(backupKey);
    const previewImport=()=>endpoint(page,"admin/backup/import","POST",()=>btn(page,"预览导入").click());
    const same=await previewImport();
    assert.equal(same.status(),200);
    assert.ok(!same.request().postData().includes(backupKey));
    await page.getByText(/没有可导入的变更/).waitFor();
    assert.equal(await btn(page,"确认导入").isDisabled(),true);
    await btn(page,"取消导入").click();
    await field(page,"使用密码加密").uncheck();
    const plain=await exportBackup(),doc=JSON.parse(plain.buffer);
    assert.equal(doc.format,"cloudtv.catalog");
    assert.ok(doc.feeds.some(f=>f.id===fData.id && f.liveIncludeList==="综合直播"));
    const getRemark=async()=> (await db.prepare("SELECT remark FROM feeds WHERE id=?").bind(fData.id).first()).remark;
    await db.prepare("UPDATE feeds SET remark='Locally edited' WHERE id=?").bind(fData.id).run();
    await picker.setInputFiles(plain);
    assert.equal((await previewImport()).status(),200);
    await page.getByText(/没有可导入的变更/).waitFor();
    await page.locator('[name="backup-mode"][value="update"]').check();
    assert.equal(await page.getByRole("table",{name:"导入预览"}).count(),0);
    const updating=await previewImport();
    assert.equal((await updating.json()).counts.feeds.updated,1);
    assert.equal(await getRemark(),"Locally edited");
    await page.getByRole("table",{name:"导入预览"}).waitFor();
    await page.locator(".backup-changes summary").click();
    await page.locator(".backup-changes").getByText("浏览器验收来源",{exact:true}).waitFor();
    await shot(page,"cloudtv-backup");
    const applied=await endpoint(page,"admin/backup/import","POST",()=>btn(page,"确认导入").click());
    assert.equal((await applied.json()).applied,true);
    await page.getByText(/导入完成/).first().waitFor();
    assert.equal(await getRemark(),doc.feeds.find(f=>f.id===fData.id).remark);
    check(true,"Edge exports encrypted and plain files, previews changes and only restores after confirmation");
    await logOut(page);
    await logIn(page,"B_test",pw);
    assert.equal(await nav(page,"users").count(),0);
    assert.equal(await nav(page,"backup").count(),0);
    assert.equal(await nav(page,"drives").count(),1);
    assert.equal(await nav(page,"metadata").count(),0);
    assert.equal(await page.evaluate(async()=> (await fetch("/api/v2/me/media-settings")).status),403);
    const devices=await endpoint(page,"me/devices","GET",()=>go(page,"devices","设备与设置"));
    assert.equal(devices.status(),200);
    assert.equal(await page.getByText("弹幕服务",{exact:true}).count(),0);
    await btn(page,"密码").click();
    await btn(page,"修改我的密码").waitFor();
    check(true,"Edge VIP can manage devices and passwords, without access to the shared metadata editor");
    await go(page,"sites","影视站");
    const one=item(page,"演示影视站 078"),two=item(page,"演示影视站 079");
    await one.getByRole("checkbox").first().check();
    await two.getByRole("checkbox").first().check();
    await page.locator('[data-action="batch"]').click();
    const vip=page.getByRole("dialog");
    await field(vip,"修改沿用管理员设置").check();
    await selectChoice(vip,"批量沿用管理员设置",/^(独立设置|关闭沿用|off|false)$/);
    await field(vip,"修改启用").check();
    await selectChoice(vip,"批量启用状态",/^(关闭|停用|off|false)$/);
    const override=await endpoint(page,"me/follow/batch","PATCH",()=>btn(vip,/应用修改|确认应用/).click());
    assert.equal(override.status(),200);
    const vipPage=await page.evaluate(async()=>await (await fetch("/api/v2/catalog",{credentials:"same-origin"})).json());
    assert.deepEqual(["078","079","080"].map(n=>{let x=vipPage.items.find(i=>i.id==="web-long-"+n);return [x.following,x.enabled]}),[[false,false],[false,false],[true,false]]);
    assert.equal((await call("/api/v2/catalog","GET",undefined,admin)).b.items.find(i=>i.id==="web-long-078").enabled,true);
    check(true,"Edge member batch combines stop-follow and enable override for both selected items only; admin unchanged");
    await go(page,"feeds","采集来源");
    const mFeed=item(page,"浏览器验收来源");await mFeed.waitFor();
    assert.ok(await mFeed.getByRole("switch",{name:/启用/}).count() && await mFeed.getByRole("switch",{name:/沿用管理员设置/}).count());
    assert.equal(await mFeed.getByRole("button",{name:/立即更新|编辑|删除/}).count(),0);
    assert.ok(!(await page.locator("body").innerText()).includes("cms.example.invalid"));
    await logOut(page);
    await logIn(page,"admin_test",pw);
    await go(page,"users","用户管理");
    const localMember="web_review_member", next=randomUUID().slice(0,7);
    await btn(page,/添加大会员|新增大会员/).click();
    const add=page.getByRole("dialog");
    await checkNewPasswords(add);
    await field(add,"用户名").fill(localMember);
    await field(add,"初始密码").fill(pw);
    await field(add,"确认初始密码").fill(pw);
    assert.equal((await endpoint(page,"admin/users","POST",()=>btn(add,/添加|保存|创建/).click())).status(),201);
    const m=item(page,localMember);
    await btn(m,"重置密码").click();
    const reset=page.getByRole("dialog");
    await checkNewPasswords(reset);
    await field(reset,"新密码").fill(next);
    await field(reset,"确认新密码").fill(next);
    const userId=(await call("/api/v2/admin/users","GET",undefined,admin)).b.find(x=>x.username===localMember).id;
    assert.equal((await endpoint(page,"admin/users/"+userId+"/password","POST",()=>btn(reset,/重置密码|确认重置|保存/).click())).status(),200);
    await btn(m,"删除").click();
    const remove=page.getByRole("dialog");
    await field(remove,"输入用户名以确认").fill(localMember);
    assert.equal((await endpoint(page,"admin/users/"+userId,"DELETE",()=>btn(remove,/确认删除|删除大会员/).click())).status(),200);
    await m.waitFor({state:"detached"});
    check(true,"Edge admin adds, resets, and explicitly confirms removal of a synthetic member");
    assert.equal(await nav(page,"devices").count(),0);
    const currentAdmin=page.locator('.account-strip[aria-label="当前管理员"]');
    assert.equal(await currentAdmin.locator('[data-action="own-password"]').count(),1);
    await btn(currentAdmin,"修改我的密码").click();
    const own=page.getByRole("dialog");await shot(page,"cloudtv-web-own-password");
    await checkNewPasswords(own);
    assert.equal(await field(own,"当前密码").getAttribute("minlength"),null);
    await field(own,"当前密码").fill(pw);
    await field(own,"新密码").fill(next);
    await field(own,"确认新密码").fill(next);
    assert.equal((await endpoint(page,"me/password","POST",()=>btn(own,"确认修改").click())).status(),200);
    await page.locator('[data-action="login"]').waitFor();
    await logIn(page,"admin_test",next);
    check(true,"Edge self-password requires the current password and signs in again with the new one");
    assert.deepEqual(errors,[]);assert.deepEqual(foreign,[]);
  } finally { await context.close(); }
}
