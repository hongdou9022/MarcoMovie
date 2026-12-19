export async function checkBrowserOps({page, check, swapFixture}) {
  const button = (name) => page.getByRole("button", {name, exact:true});
  await button("影视站").click();
  await button("批量导入影视站").click();
  const site = {name:"批量测试甲",type:1,api:"https://media.example.invalid/ui-a"};
  await page.getByLabel("影视站 JSON").fill(JSON.stringify({sites:[
    site, {...site,name:"批量重复"}, {...site,name:"批量测试乙",api:"https://media.example.invalid/ui-b"},
    {...site,name:"批量非法",api:"http://127.0.0.1/private"},
  ]}));
  await button("预览导入").click();
  await page.getByText("重复，已跳过", {exact:true}).waitFor();
  await page.getByText("无效或不可下发", {exact:true}).waitFor();
  check(await page.getByRole("checkbox",{name:"选择 批量测试甲",exact:true}).count() === 0, "Edge previews bulk sites without writing");
  await button("确认导入").click();
  await page.getByText("已导入 2 个影视站", {exact:true}).waitFor();
  const selectA = page.getByRole("checkbox",{name:"选择 批量测试甲",exact:true});
  const selectB = page.getByRole("checkbox",{name:"选择 批量测试乙",exact:true});
  await selectA.check();
  await selectB.check();
  await button("批量停用").click();
  const rowA = page.getByRole("row").filter({has:selectA});
  const rowB = page.getByRole("row").filter({has:selectB});
  await rowA.getByRole("button",{name:"已停用",exact:true}).waitFor();
  await rowB.getByRole("button",{name:"已停用",exact:true}).waitFor();
  check(true, "Edge commits valid import and bulk disables selected stations");
  await selectA.check();
  await selectB.check();
  page.once("dialog", d => d.dismiss());
  await button("批量删除").click();
  check(await selectA.count() === 1, "Edge cancellation keeps stations");
  page.once("dialog", d => d.accept());
  await button("批量删除").click();
  await page.getByText("已删除 2 个影视站", {exact:true}).waitFor();
  await selectA.waitFor({state:"detached"});
  await selectB.waitFor({state:"detached"});
  check(true, "Edge confirms bulk deletion");
  await button("订阅源").click();
  await page.getByLabel("名称",{exact:true}).fill("浏览器验收源");
  await page.getByLabel("已审核的订阅源 HTTPS 地址",{exact:true}).fill("https://cms.example.invalid/browser-fixture");
  await button("保存").click();
  const source = page.getByRole("row").filter({hasText:"浏览器验收源"});
  await source.getByText(/^更新完成/).waitFor({timeout:20000}).catch(async e => {
    console.log("FEED UI", (await page.locator("main").innerText()).slice(-1400)); throw e;
  });
  check(true, "Edge real add feed waits for initial line reconciliation");
  swapFixture();
  await source.getByRole("button", {name:"立即更新",exact:true}).click();
  await source.getByText(/^更新完成：新增 1/).waitFor({timeout:20000});
  await button("订阅线路").click();
  await page.getByText("Browser refresh result", {exact:true}).first().waitFor();
  check(true, "Edge immediate refresh fetches source now, reconciles, displays delta and new line");
}
