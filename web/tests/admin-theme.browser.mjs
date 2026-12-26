import assert from "node:assert/strict";
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { extname, resolve, sep } from "node:path";
import { chromium } from "playwright-core";

// Run from web/ after npm run build:admin. All API calls are intercepted
// by Playwright and use synthetic data. No running CloudTV service is used.
const root = fileURLToPath(new URL("../dist/admin/", import.meta.url));
const mime = { ".html": "text/html; charset=utf-8", ".js": "text/javascript",
  ".css": "text/css", ".svg": "image/svg+xml", ".png": "image/png", ".woff2": "font/woff2" };
const server = createServer(async (req, res) => {
  try {
    const pathname = new URL(req.url, "http://127.0.0.1").pathname;
    const path = resolve(root, "." + (pathname === "/" ? "/index.html" : pathname));
    if (!path.startsWith(resolve(root) + sep)) throw Error("Invalid path");
    const body = await readFile(path);
    res.writeHead(200, { "Content-Type": mime[extname(path)] || "application/octet-stream" });
    res.end(body);
  } catch {
    res.writeHead(404);
    res.end("Not found");
  }
});

const admin = { id: "test-admin", username: "测试管理员", role: "admin" };
const catalog = {
  modeRevision: 1, global: {}, categories: {},
  items: [
    { id: "line-1", category: "custom_lines", name: "测试自定义线路", enabled: true, priority: 1, tags: [] },
    { id: "site-1", category: "sites", name: "光影剧场", enabled: true, priority: 10, tags: ["电影", "高清"], remark: "测试" },
    { id: "site-2", category: "sites", name: "星河影院", enabled: false, priority: 20, tags: ["剧集"] },
  ],
};
const capabilities = { recycleBin: true, driveSettings: true, driveQr: true,
  sharedMetadata: true, adminWebOnly: true };
const metadata = { revision: 0, tmdb: { mode: "disabled", configured: false, language: "zh-CN" },
  mdblist: { mode: "disabled", configured: false }, ratings: { tmdb: true } };

async function mockApi(context, origin, admin) {
  let signedIn = false;
  const unexpected = [];
  await context.route("**/*", async route => {
    const request = route.request();
    const url = new URL(request.url());
    if (url.origin !== origin) {
      unexpected.push("External request: " + url.origin);
      return route.abort();
    }
    if (!url.pathname.startsWith("/api/")) return route.continue();
    const path = url.pathname.slice("/api/v2/".length);
    const key = request.method() + " " + path;
    let status = 200, json;
    if (key === "GET bootstrap/status") json = { initialized: true };
    else if (key === "POST auth/login") {
      signedIn = true;
      json = { user: admin, csrf: "synthetic-csrf" };
    } else if (key === "GET me" && signedIn) json = admin;
    else if (key === "GET catalog" && signedIn) json = catalog;
    else if (key === "GET me/media-settings" && signedIn) json = metadata;
    else if (key === "GET me/drive-settings" && signedIn) json = { revision: 0, drives: {} };
    else if (key === "POST auth/refresh" || key === "GET me") {
      status = 401;
      json = { error: "unauthenticated" };
    } else {
      unexpected.push(key);
      status = 404;
      json = { error: "unexpected_test_request" };
    }
    return route.fulfill({ status, json });
  });
  return unexpected;
}

async function checkTheme(page, theme) {
  await page.locator(`html[data-theme="${theme}"]`).waitFor();
  const state = await page.evaluate(() => ({
    scheme: getComputedStyle(document.documentElement).colorScheme,
    background: getComputedStyle(document.body).backgroundColor,
  }));
  assert.equal(state.scheme, theme);
  return state.background;
}

async function checkWidth(page) {
  const size = await page.evaluate(() => ({
    viewport: document.documentElement.clientWidth,
    document: document.documentElement.scrollWidth,
    body: document.body.scrollWidth,
  }));
  assert.ok(size.document <= size.viewport && size.body <= size.viewport,
    "Page overflows horizontally: " + JSON.stringify(size));
}

async function toggle(page) {
  await page.locator("[data-theme-toggle]:visible").click();
}

async function run(browser, origin, viewport, colorScheme, identity = admin,
  { hasRecycle = true, sharedMetadata = true } = {}) {
  const context = await browser.newContext({ viewport, colorScheme });
  try {
    const unexpected = await mockApi(context, origin, identity);
    const page = await context.newPage(), errors = [];
    page.on("pageerror", error => errors.push(error.message));
    page.setDefaultTimeout(8000);
    await page.goto(origin);
    await page.locator('[data-action="login"]').waitFor();
    const initial = await checkTheme(page, colorScheme);
    await checkWidth(page);
    const opposite = colorScheme === "light" ? "dark" : "light";
    await toggle(page);
    const alternate = await checkTheme(page, opposite);
    assert.notEqual(initial, alternate, "Theme must change the page background");
    assert.equal(await page.evaluate(() => localStorage.getItem("cloudtv:web-theme")), opposite);
    await page.reload();
    await page.locator('[data-action="login"]').waitFor();
    await checkTheme(page, opposite);
    await page.getByLabel("用户名", { exact: true }).fill("测试管理员");
    await page.getByLabel("密码", { exact: true }).fill("synthetic-password");
    await page.locator('[data-action="login"]').click();
    await page.getByRole("heading", { name: "影视站", exact: true }).waitFor();
    await page.getByText("光影剧场", { exact: true }).waitFor();
    assert.equal(await page.locator('[data-page="recycle-bin"]').count(), Number(hasRecycle));
    assert.equal(await page.locator('[data-page="drives"]').count(), 0, "administrator has no personal drive page");
    assert.equal(await page.locator('[data-page="devices"]').count(), 0, "administrator has no client device page");
    await checkTheme(page, opposite);
    await checkWidth(page);
    const table = page.locator(".catalog .table-scroll");
    assert.ok(await table.evaluate(el => el.scrollWidth <= el.clientWidth + 1), "Catalog actions clipped");
    await page.getByRole("button", { name: "优先级" }).click();
    assert.equal(await page.locator("[data-item-id]").first().getAttribute("data-item-id"), "site-2");
    await page.getByRole("button", { name: "光影剧场 更多操作" }).click();
    await page.getByRole("button", { name: "删除", exact: true }).click();
    await page.getByRole("button", { name: "取消", exact: true }).click();
    await toggle(page);
    await checkTheme(page, colorScheme);
    assert.equal(await page.evaluate(() => localStorage.getItem("cloudtv:web-theme")), colorScheme);
    await page.reload();
    await page.getByRole("heading", { name: "影视站", exact: true }).waitFor();
    await checkTheme(page, colorScheme);
    await checkWidth(page);
    const feeds = page.locator('[data-page="feeds"]');
    if (viewport.width <= 860 && !(await feeds.isVisible())) {
      await page.locator("[data-menu-toggle]:visible").click();
    }
    assert.equal(await page.locator('[data-page="recycle-bin"]').count(), Number(hasRecycle));
    await feeds.click();
    await page.getByRole("heading", { name: "采集来源", exact: true }).waitFor();
    await checkWidth(page);
    if (viewport.width > 860) {
      await page.locator('[data-page="custom_lines"]').click();
      await page.getByRole("button", { name: "测试自定义线路 更多操作" }).click();
      await page.getByRole("button", { name: hasRecycle ? "移入回收站" : "删除", exact: true }).click();
      await page.getByText(hasRecycle ? /可从回收站还原/ : /永久删除.*无法恢复/).waitFor();
      await page.getByRole("button", { name: "取消", exact: true }).click();
      await page.locator('[data-page="metadata"]').click();
      await page.getByRole("heading", { name: "影视元数据", exact: true }).waitFor();
      await page.getByText("密钥会下发到" + (sharedMetadata ? "所有大会员" : "当前账号") + "的适用设备", { exact: false }).waitFor();
    }
    assert.deepEqual(errors, [], "Unexpected browser errors");
    assert.deepEqual(unexpected, [], "Unexpected network requests");
    console.log(`PASS ${viewport.width}x${viewport.height}, ${colorScheme} system: login, workspace, theme persistence, navigation, width`);
  } finally {
    await context.close();
  }
}

async function checkDriveCapabilities(browser, origin, identity, { hasDrives, hasQr }) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  try {
    const unexpected = await mockApi(context, origin, identity), page = await context.newPage();
    await page.goto(origin);
    await page.locator('[data-action="login"]').waitFor();
    await page.getByLabel("用户名", { exact: true }).fill("测试大会员");
    await page.getByLabel("密码", { exact: true }).fill("synthetic-password");
    await page.locator('[data-action="login"]').click();
    await page.getByRole("heading", { name: "影视站", exact: true }).waitFor();
    assert.equal(await page.locator('[data-page="drives"]').count(), Number(hasDrives));
    assert.equal(await page.locator('[data-page="recycle-bin"]').count(), 0, "VIP has no administrator recycle bin");
    assert.equal(await page.locator('[data-page="metadata"]').count(), 0, "VIP cannot edit global metadata");
    assert.equal(await page.locator('[data-page="devices"]').count(), 1);
    if (hasDrives) {
      await page.locator('[data-page="drives"]').click();
      await page.locator('[data-drive="quark"]').waitFor();
      assert.equal(await page.locator(".scan-action").count(), hasQr ? 7 : 0);
      await page.getByRole("button", { name: "配置 夸克网盘", exact: true }).click();
      await page.getByRole("button", { name: "取消", exact: true }).click();
    }
    assert.deepEqual(unexpected, [], "Unexpected capability-page requests");
    console.log(`PASS VIP drive capabilities: settings=${hasDrives}, qr=${hasQr}`);
  } finally {
    await context.close();
  }
}

await new Promise((resolve, reject) => {
  server.once("error", reject);
  server.listen(0, "127.0.0.1", resolve);
});
let browser;
try {
  const origin = "http://127.0.0.1:" + server.address().port;
  browser = await chromium.launch({ channel: process.env.CLOUDTV_BROWSER_CHANNEL || "msedge", headless: true });
  await run(browser, origin, { width: 1440, height: 900 }, "light");
  await run(browser, origin, { width: 1440, height: 900 }, "dark", { ...admin, adminApi: "go-v1" },
    { hasRecycle: false, sharedMetadata: false });
  await run(browser, origin, { width: 1440, height: 900 }, "light",
    { ...admin, adminApi: "go-v1", adminCapabilities: capabilities });
  await run(browser, origin, { width: 1440, height: 900 }, "dark",
    { ...admin, adminApi: "go-v1", adminCapabilities: { recycleBin: "true", sharedMetadata: 1 } },
    { hasRecycle: false, sharedMetadata: false });
  await run(browser, origin, { width: 390, height: 844 }, "dark");
  await run(browser, origin, { width: 320, height: 740 }, "light");
  const vip = { id: "test-vip", username: "测试大会员", role: "vip" };
  await checkDriveCapabilities(browser, origin, vip, { hasDrives: true, hasQr: true });
  await checkDriveCapabilities(browser, origin, { ...vip, adminApi: "go-v1" }, { hasDrives: false, hasQr: false });
  await checkDriveCapabilities(browser, origin,
    { ...vip, adminApi: "go-v1", adminCapabilities: capabilities }, { hasDrives: true, hasQr: true });
  await checkDriveCapabilities(browser, origin,
    { ...vip, adminApi: "go-v1", adminCapabilities: { driveSettings: true } }, { hasDrives: true, hasQr: false });
  await checkDriveCapabilities(browser, origin,
    { ...vip, adminApi: "go-v1", adminCapabilities: { driveSettings: "true", driveQr: true } },
    { hasDrives: false, hasQr: false });
} finally {
  await browser?.close();
  await new Promise(resolve => server.close(resolve));
}
