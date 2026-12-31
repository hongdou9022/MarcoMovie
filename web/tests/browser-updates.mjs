import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { join } from "node:path";
import { mkdir } from "node:fs/promises";

export async function checkBrowser({root,password}) {
  const out=process.env.CLOUDTV_UPDATE_SCREENSHOTS;
  if(out)await mkdir(out,{recursive:true});
  const browser=await chromium.launch({channel:"msedge",headless:true});
  const errors=[];
  try {
    async function login(username) {
      const page=await browser.newPage({viewport:{width:1366,height:940},colorScheme:"light"});
      page.setDefaultTimeout(8000);
      page.on("pageerror",e=>errors.push(e.name));
      await page.route("**/*",route=>{
        if(new URL(route.request().url()).origin===root.origin)return route.continue();
        errors.push("external request");return route.abort();
      });
      await page.goto(root.href);
      await page.getByLabel("用户名",{exact:true}).fill(username);
      await page.locator('[autocomplete="current-password"]').fill(password);
      await page.locator('[data-action="login"]').click();
      await page.locator('[data-page="sites"]:not(:disabled)').waitFor();
      return page;
    }
    const member=await login("member");
    assert.equal(await member.locator('[data-page="updates"]').count(),0);
    await member.close();
    const p=await login("owner");
    const label=name=>p.getByLabel(name,{exact:true});
    const click=name=>p.getByRole("button",{name,exact:true}).click();
    const save=()=>click("保存配置");
    const check=()=>click("立即检查");
    const busy=()=>p.locator('.updates-page[aria-busy="false"]').waitFor();
    async function screen(width,theme="light") {
      await p.setViewportSize({width,height:width>700?940:848});
      await p.emulateMedia({colorScheme:theme});
      await p.evaluate(()=>window.scrollTo(0,0));
      await p.evaluate(()=>document.fonts.ready);
      await p.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))));
      const size=await p.evaluate(()=>[document.documentElement.scrollWidth,window.innerWidth]);
      assert(size[0]<=size[1]+1,"unexpected horizontal overflow "+size.join("/"));
      if(out)await p.screenshot({path:join(out,"updates-"+width+"-"+theme+".png"),fullPage:true,animations:"disabled"});
    }
    await p.locator('[data-page="updates"]').click();
    await label("GitHub 仓库地址").waitFor();
    assert.equal(await label("自动检查间隔").locator("option").count(),24);
    assert.equal(await label("启用更新提示").getAttribute("aria-checked"),"false");
    await label("GitHub 仓库地址").fill("not-a-repository");
    await save();
    await p.getByText(/请填写 GitHub 仓库地址/).waitFor();
    await label("GitHub 仓库地址").fill("https://github.com/hongdou9022/MarcoMovie/releases");
    await label("自动检查间隔").selectOption("6");
    await label("启用更新提示").click();
    await label("允许预览版").click();
    const before=(await label("GitHub 仓库地址").boundingBox()).y;
    await click("保存并检查");
    await busy();
    await p.locator(".up-board .up-chip.success").first().waitFor();
    assert.equal(await p.locator(".up-release:not(.up-columns)").count(),5);
    assert.equal((await label("GitHub 仓库地址").boundingBox()).y,before,"save must not displace form");
    await screen(1366);
    await screen(390);
    await screen(1024,"dark");
    await screen(320);
    await screen(1280);
    const input=label("自定义 HTTPS 代理地址");
    await input.fill("file:///denied");
    await click("添加");
    await p.getByText(/请填写公开的 HTTPS/).waitFor();
    await input.fill("https://cdn.example.org/cache");
    await input.press("Enter");
    await click("设为首选 cdn.example.org/cache");
    await save(); await busy();
    assert.equal(await p.locator(".up-route label").first().textContent(),"cdn.example.org/cache");
    await p.locator('[data-page="sites"]').click();
    await p.locator('[data-page="updates"]').click();
    await label("GitHub 仓库地址").waitFor();
    assert.equal(await p.locator(".up-route label").first().textContent(),"cdn.example.org/cache");
    assert.equal(await label("自动检查间隔").inputValue(),"6");
    await click("移除 cdn.example.org/cache");
    const enabled=p.locator('.up-route input[type="checkbox"]');
    await enabled.nth(0).uncheck();await enabled.nth(1).uncheck();
    await p.getByText("仅使用直连",{exact:true}).waitFor();
    await save();await busy();await check();await busy();
    await click("试算设备版本");
    await label("已安装构建号").fill("101");
    await label("Android API").fill("22");
    await p.getByText("新版本不支持该系统或架构",{exact:true}).waitFor();
    await label("Android API").fill("23");
    await p.getByText(/发现新版 1\.0\.102/).waitFor();
    await label("已安装构建号").fill("102");
    await p.getByText("已是最新版本",{exact:true}).waitFor();
    await label("客户端渠道").selectOption("preview");
    await label("架构").selectOption("arm64-v8a");
    await p.getByText(/发现新版 1\.0\.103/).waitFor();
    await screen(375,"dark");
    assert.deepEqual(errors,[]);
    console.log("PASS updates browser: roles, edits, persisted priority, preview, six viewports, light/dark");
  } finally {await browser.close()}
}
