import { authHeaders, webLogin } from "./web-auth.mjs";
import { Miniflare } from "miniflare";
import { build } from "esbuild";
import { readFile, readdir } from "node:fs/promises";
import { resolve, relative, sep } from "node:path";
import { randomBytes } from "node:crypto";
import assert from "node:assert/strict";
const bootstrap = randomBytes(32).toString("hex");
const at = resolve("dist/admin");
const measureBaseline = process.argv.includes("--capacity");
const baselineMetrics = new Map();
const bundle = (
  await build({
    ...(measureBaseline ? {stdin:{contents:(await import("./library-harness.mjs")).wrapper,resolveDir:process.cwd(),sourcefile:"baseline-fixture.ts",loader:"ts"}} : {entryPoints: ["worker/src/index.ts"]}),
    write: false,
    bundle: true,
    format: "esm",
    platform: "browser",
    external: ["cloudflare:workers"],
  })
).outputFiles[0].text;
let revalidationHits = 0;
const tvDraft = "http://仓库.example.invalid:25252/测试路径";
const tvChain = [new URL(tvDraft).href, "https://cms.example.invalid/nested/list", "https://cms.example.invalid/nested/sites"];
const tvHits = [], fallbackHits = [];
const mixedFeedUrl = "https://cms.example.invalid/mixed-rules";
const downloadPage = () => new Response('<html><script>{"sites":[]}</script>fixture-download</html>', {
  headers: { "content-type": "text/html" },
});
let catalogIsHtml = false;
let fixtureSites = [
  {
    key: "stable-A",
    name: "Allowed Alpha",
    type: 1,
    api: "https://media.example.invalid/a",
  },
  {
    key: "stable-B",
    name: "Blocked Beta",
    type: 1,
    api: "https://media.example.invalid/b",
  },
];
const makeFixture = (onOutbound) => new Miniflare({
  outboundService: async (req) => {
    onOutbound?.();
    const tvbox = req.headers.get("user-agent") === "okhttp/3.15";
    if (req.url === mixedFeedUrl) {
      const etag = '"mixed-rules-v1"';
      if (req.headers.get("if-none-match") === etag) {
        revalidationHits++;
        return new Response(null, { status: 304, headers: { etag } });
      }
      const sites = ["电影", "禁Ａ", "禁Ａ 高清", "禁Ｂ", "私密点播"].map((name, i) =>
        ({ name, type: 1, api: "./vod/" + i }));
      sites[4].headers = { Authorization: "fixture-private" };
      const lives = ["新闻", "禁Ｂ", "禁Ｂ 高清", "禁Ａ"].map((name, i) =>
        ({ name, url: "./tv/" + i + ".m3u" }));
      lives.push({ name: "私密直播", url: "./private.m3u?token=fixture-private" });
      return Response.json({ sites, lives }, { headers: { etag } });
    }
    if (new URL(req.url).hostname === new URL(tvDraft).hostname && new URL(req.url).pathname.startsWith("/portal-")) {
      const button = (url) => '<div data-category="空壳接口" data-type="copy" data-badge="主用" data-url="' + url + '"></div>';
      const other = "http://cms.example.invalid/secondary";
      const scenario = new URL(req.url).pathname.slice("/portal-".length);
      const markup = {
        good: button(tvDraft),
        ambiguous: button(tvDraft) + button(other),
        foreign: button(other),
        script: "<script>" + button(tvDraft) + "</script>",
      }[scenario];
      return new Response("<html><body>" + markup + "</body></html>");
    }
    if (tvChain.includes(req.url)) {
      tvHits.push(req.url);
      if (!tvbox || req.headers.get("accept") !== "application/json") return downloadPage();
      if (req.url === tvChain[0]) return Response.redirect(tvChain[1], 302);
      if (req.url === tvChain[1]) return Response.json({ urls: [{ url: "./sites" }] });
      return new Response(JSON.stringify({ sites: fixtureSites }), {
        headers: { "content-type": "text/html", etag: '"draft-only"' },
      });
    }
    if (req.url === "https://cms.example.invalid/batch") {
      const sites = Array.from({ length: 155 }, (_, i) => ({
        key: "item-" + i, type: "3", api: "csp_Demo", ext: "./item-" + i,
      }));
      return new Response("data**" + Buffer.from(JSON.stringify({ video: { sites } })).toString("base64url"));
    }
    if (req.url === "https://cms.example.invalid/download" ||
        (catalogIsHtml && req.url === "http://192.0.2.10:8080/catalog")) return downloadPage();
    if (req.url === "https://cms.example.invalid/json-only" || req.url === "https://cms.example.invalid/web-first") {
      fallbackHits.push(tvbox);
      if (tvbox) return req.url.endsWith("json-only") ? new Response(null, { status: 406 }) : downloadPage();
      return Response.json({ sites: fixtureSites });
    }
    if (req.url === "https://cms.example.invalid:8443/draft")
      return Response.json({ urls: [{ url: "http://192.0.2.1:8081/child" }] });
    if (req.url === "http://192.0.2.1:8081/child")
      return Response.redirect("https://[2001:db8::2]:9443/sites", 302);
    if (req.url === "https://[2001:db8::2]:9443/sites") {
      return Response.json({ spider: "http://cdn.example.invalid/plugin.jar;md5;" + "ab".repeat(16),
        sites: ["秒播 A", "秒播 网盘", "其他"].map((name, i) => ({
          name, type: 3, api: "csp_Test", key: String(i), ext: "http://media.example.invalid/api"
        })) });
    }
    if (req.url !== "http://192.0.2.10:8080/catalog" && new URL(req.url).hostname !== "cms.example.invalid")
      throw Error("non-fixture request");
    const body = JSON.stringify({ sites: fixtureSites });
    const etag =
      '"' + Buffer.from(body).toString("base64url").slice(-420) + '"';
    if (req.headers.get("if-none-match") === etag) {
      revalidationHits++;
      return new Response(null, { status: 304, headers: { etag } });
    }
    return new Response(body, {
      headers: { etag, "content-type": "application/json" },
    });
  },
  modules: true,
  script: bundle,
  compatibilityDate: "2025-11-01",
  d1Databases: ["DB"],
  durableObjects: {
    PUBLISHER: { className: "PublishCoordinator", useSQLite: true },
  },
  queueProducers: { JOBS: "cloudtv-jobs" },
  queueConsumers: { "cloudtv-jobs": { maxBatchSize: 4, maxBatchTimeout: 0 } },
  bindings: {
    STAGE: "local",
    BOOTSTRAP_SECRET: bootstrap,
    CATALOG_KEY: randomBytes(32).toString("base64"),
    METADATA_KEY: randomBytes(32).toString("base64"),
  },
  serviceBindings: {
    ASSETS: async (req) => {
      const p = resolve(at, "." + new URL(req.url).pathname);
      if (relative(at, p).startsWith(".."))
        return new Response(null, { status: 404 });
      try {
        return new Response(await readFile(p), {
          headers: {
            "Content-Type": p.endsWith(".js")
              ? "text/javascript"
              : p.endsWith(".css")
                ? "text/css"
                : "text/html",
          },
        });
      } catch {
        return new Response(null, { status: 404 });
      }
    },
  },
});
const mf = makeFixture();
const migrations = (await readdir("migrations")).filter(name => /^\d{4}_.+\.sql$/.test(name)).sort();
async function applyMigrations(store) {
  for (const name of migrations) {
    const sql = await readFile("migrations/" + name, "utf8");
    // D1 exec treats each physical line as a statement. Preserve trigger lines
    // and skip comment/empty-only lines (the real Wrangler parser ignores them).
    await store.exec(sql.split(/\r?\n/).filter(line=>line.trim()&&!line.trimStart().startsWith("--")).join("\n"));
  }
}
let checks = 0;
function check(ok, desc) {
  assert.ok(ok, desc);
  console.log("PASS " + ++checks + " " + desc);
}
const root = await mf.ready;
const db = await mf.getD1Database("DB");
const pw = "synthetic-only-" + randomBytes(16).toString("hex");
async function call(path, method = "GET", body, who, headers = {}, worker = mf) {
  const r = await worker.dispatchFetch(new URL(path, await worker.ready), {
    method,
    headers: {
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
      ...authHeaders(who),
      ...headers,
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  if (worker === mf && measureBaseline && r.status<400) {
    const stats=r.headers.get("x-fixture-d1");
    if(stats){
      const [queries,reads,writes]=stats.split(",").map(Number);
      const route=method+" "+path.split("?")[0].replace(/\b[a-f0-9]{8}-[a-f0-9-]{27,36}\b/gi,":id").replace(/\/s\/[^/]+\//g,"/s/:redacted/");
      // Aggregate a public route template; never include credentials, body or account IDs.
      if(/^((GET|POST|DELETE|PUT|PATCH) )\/api\/v2\//.test(route)){
        const bucket=baselineMetrics.get(route)??{samples:0,queries:0,reads:0,writes:0};
        bucket.samples++;bucket.queries+=queries;bucket.reads+=reads;bucket.writes+=writes;baselineMetrics.set(route,bucket)
      }
    }
  }
  const t = await r.text();
  let v;
  try {
    v = JSON.parse(t);
  } catch {
    v = t;
  }
  return { status: r.status, b: v, headers: r.headers };
}
async function checkCatalogBackup(admin, member, mixedId) {
  const path = "/api/v2/admin/backup", restore = path + "/import";
  for (const [who, status] of [[undefined, 401], [member.accessToken, 403]]) {
    assert.equal((await call(path, "GET", undefined, who)).status, status);
    assert.equal((await call(restore, "POST", {}, who)).status, status);
  }
  check(true, "catalog export and import require an administrator, even for previews");

  // Enrich the existing mixed feed, then round-trip into a new database with another CATALOG_KEY.
  const source = (url, method, body) => call("/api/v2/admin/" + url, method, body, admin);
  const site = await source("sites", "POST", {
    site: { name: "Backup site", type: 1, api: "https://media.example.invalid/site" },
    metadata: { legacyKey: "backup-site", isHomeSearch: true, remark: "site note" },
  });
  const live = await source("custom-lines", "POST", {
    live: { name: "Manual live", url: "https://media.example.invalid/live.m3u" }, enabled: false,
  });
  const label = await source("tags", "POST", { name: "Backup tag" });
  let requests = 0;
  const target = makeFixture(() => requests++);
  try {
    const tags = { operation: "add", tagIds: [label.b.id] };
    const managed = (await db.prepare("SELECT id FROM lines WHERE feed_id=? ORDER BY ordinal LIMIT 1")
      .bind(mixedId).first()).id;
    for (const [category, id] of [["feeds", mixedId], ["subscription_lines", managed]]) {
      assert.equal((await source("catalog/batch", "PATCH", {
        category, ids: [id], tags, remark: "backup note", priority: 72,
      })).status, 200);
    }
    const exported = await source("backup", "GET");
    const backup = exported.b, dump = JSON.stringify(backup);
    check(exported.status === 200 && exported.headers.get("cache-control")?.includes("no-store") &&
      backup.format === "cloudtv.catalog" && backup.version === 1 && Number.isFinite(Date.parse(backup.exportedAt)) &&
      ![pw, bootstrap, member.accessToken, admin["X-CSRF-Token"],
        ...admin.Cookie.split("; ").map(pair => pair.split("=")[1]),
        "admin_test", "A_test", "b-phone", "admin-windows", "url_cipher", "password_hash",
        "fixture-private"].some(value => dump.includes(value)),
      "admin backup is versioned, non-cacheable and excludes account, device and session data");
    const targetDB = await target.getD1Database("DB");
    await applyMigrations(targetDB);
    const request = (url, method, body, token) => call(url, method, body, token, {}, target);
    const account = { username: "restore_admin", password: pw };
    assert.equal((await request("/api/v2/bootstrap", "POST", account, bootstrap)).status, 201);
    const session = await webLogin(target, account);
    const read = async () => (await request(path, "GET", undefined, session)).b;
    const load = (data, mode = "merge", confirm) =>
      request(restore, "POST", { backup: data, mode, confirm }, session);
    const preview = (await load(backup)).b;
    const categories = ["feeds", "sites", "customLines", "managedLines", "lives", "tags"];
    const empty = await read();
    check(preview.applied === false && !!preview.token && categories.every(k => preview.counts[k].created > 0) &&
      !empty.feeds.length && !empty.lines.length && !empty.tags.length,
      "preview counts all six categories without writing the destination");
    const invalid = structuredClone(backup);
    invalid.lines.at(-1).payload.headers = { Authorization: "fixture-private" };
    const bad = await load(invalid);
    check(bad.status === 400 && bad.b.error === "invalid_backup" &&
      !JSON.stringify(bad.b).includes("fixture-private") && !(await read()).lines.length,
      "a private payload fails validation without reflecting the value or restoring a partial catalog");

    const imported = await load(backup, "merge", preview.token);
    assert.equal(imported.status, 200);
    const restored = await read();
    const feed = restored.feeds.find(row => row.url === mixedFeedUrl);
    const tag = restored.tags.find(row => row.name === "Backup tag");
    const linked = restored.lines.filter(row => row.feedId === feed?.id);
    const state = await targetDB.prepare("SELECT (SELECT count(*) FROM users) users, (SELECT count(*) FROM runs) runs, (SELECT count(*) FROM outbox WHERE kind='fetch') fetches").first();
    check(imported.b.applied && requests === 0 && state.users === 1 && !state.runs && !state.fetches &&
      restored.lines.length === backup.lines.length && restored.feeds.length === backup.feeds.length &&
      feed?.liveIncludeList === "禁b" && feed.includeList === "禁a" && feed.tags.includes(tag.id) &&
      linked.length === 4 && linked.filter(row => row.payload.url).length === 2 &&
      linked.some(row => row.priorityOverride === 72 && row.remark === "backup note" && row.tags.includes(tag.id)) &&
      restored.lines.some(row => row.settings?.legacyKey === "backup-site" && row.settings.isHomeSearch) &&
      restored.lines.some(row => row.payload.name === "Manual live" && !row.enabled),
      "cross-key restore retains rules, managed links, tags, priorities, site metadata and live flags without fetching");
    const repeat = (await load(backup)).b;
    check(categories.every(k => repeat.counts[k].created === 0 && repeat.counts[k].updated === 0 &&
      repeat.counts[k].skipped === preview.counts[k].created), "repeat merge is idempotent");

    const edited = structuredClone(backup);
    edited.feeds.find(row => row.url === mixedFeedUrl).remark = "changed note";
    const skipped = (await load(edited)).b;
    check(skipped.counts.feeds.updated === 0 && skipped.counts.feeds.skipped === backup.feeds.length,
      "merge preserves matched destination feeds even when the uploaded settings differ");
    const plan = (await load(edited, "update")).b;
    const changed = await load(backup, "update", plan.token);
    check(plan.counts.feeds.updated === 1 && changed.status === 409 && changed.b.error === "backup_changed" &&
      (await read()).feeds.find(row => row.url === mixedFeedUrl).remark === "backup note",
      "a preview confirmation cannot be reused for different data");
    const result = await load(edited, "update", plan.token);
    const updated = await read();
    check(result.b.applied && !requests && updated.feeds.find(row => row.id === feed.id).remark === "changed note" &&
      updated.lines.length === restored.lines.length &&
      (await source("backup", "GET")).b.feeds.find(row => row.id === mixedId).remark === "backup note",
      "confirmed update changes the matched entry in the destination only");

    const remapped = structuredClone(updated);
    const movedFeed = remapped.feeds.find(f=>f.id===mixedId);
    movedFeed.id = "other-installation-feed";
    for (const line of remapped.lines.filter(l => l.feedId === mixedId)) {
      line.feedId = movedFeed.id;
      line.id = "other-" + line.id;
    }
    movedFeed.remark = "new from another installation";
    const replan = (await load(remapped, "update")).b;
    check(replan.counts.feeds.updated === 1 && replan.details.length === 1 &&
      replan.details[0].name === movedFeed.name && !JSON.stringify(replan.details).includes(mixedFeedUrl),
      "natural feed and child identities match across installations and only names appear in the preview");
    await targetDB.prepare("UPDATE feeds SET remark='changed during preview' WHERE id=?").bind(mixedId).run();
    const stale = await load(remapped, "update", replan.token);
    check(stale.status === 409 && stale.b.error === "backup_changed" &&
      (await read()).feeds.find(f=>f.id===mixedId).remark === "changed during preview",
      "in-flight catalog changes invalidate the preview without overwriting newer edits");
    const orphan = structuredClone(updated);
    orphan.lines.find(row=>row.feedId===mixedId).feedId = "not-in-backup";
    check((await load(orphan)).status === 400, "broken feed references reject the whole backup");

    const large = structuredClone(updated);
    const template = large.lines.find(row=>row.kind==="sites");
    for(let n=0;n<650;n++) {
      const key = "restored-site-"+n;
      large.lines.push({...template,id:key,identity:key,remark:"x".repeat(390),settings:null,
        payload:{name:key,type:1,api:"https://media.example.invalid/backup/"+n}});
    }
    const bulk = (await load(large)).b;
    const bulkResult = await load(large,"merge",bulk.token);
    check(JSON.stringify(large).length>262144 && bulkResult.b.applied && bulkResult.b.counts.sites.created===650 &&
      (await read()).lines.length===large.lines.length, "bulk restore includes snapshots beyond the usual request limit");

  } finally {
    await target.dispose();
    await source("tags/" + label.b.id, "DELETE");
    await source("sites/" + site.b.id, "DELETE");
    await source("custom-lines/" + live.b.id, "DELETE");
  }
}
try {
  await applyMigrations(db);
  const { checkAccountControls } = await import("./account-controls.mjs");
  await checkAccountControls({ bundle, check });
  const unknown = await call("/api/v2/not-implemented");
  check(
    unknown.status === 404 && unknown.b.error === "not_found",
    "unknown API is a structured 404 even signed out",
  );
  const first = await call(
    "/api/v2/bootstrap",
    "POST",
    { username: "admin_test", password: pw },
    bootstrap,
  );
  check(first.status === 201, "one-time local bootstrap");
  check(
    (
      await call(
        "/api/v2/bootstrap",
        "POST",
        { username: "other_test", password: pw },
        bootstrap,
      )
    ).status === 409,
    "bootstrap cannot run twice",
  );
  const login = async (name, kind, install) =>
    (
      await call("/api/v2/auth/login", "POST", {
        username: name,
        password: pw,
        clientKind: kind,
        installationId: install,
      })
    ).b;
  const admin = await webLogin(mf, { username: "admin_test", password: pw });
  const denied = await call("/api/v2/auth/login", "POST", {
    username: "admin_test", password: pw, clientKind: "windows", installationId: "admin-windows",
  });
  check(denied.status === 403 && denied.b.error === "vip_required" && !denied.b.accessToken &&
    !denied.b.refreshToken && !denied.headers.has("set-cookie") &&
    !(await db.prepare("SELECT id FROM devices WHERE user_id=?").bind(first.b.id).first()),
    "admin can sign into the website only; no device or tokens created");
  const noCsrf = await call("/api/v2/admin/users", "POST", {}, { ...admin, "X-CSRF-Token": "" });
  check(noCsrf.status === 403 && noCsrf.b.error === "csrf", "administrator writes require browser CSRF");
  const A = (
    await call(
      "/api/v2/admin/users",
      "POST",
      { username: "A_test", role: "vip", password: pw },
      admin,
    )
  ).b.id;
  const B = (
    await call(
      "/api/v2/admin/users",
      "POST",
      { username: "B_test", role: "vip", password: pw },
      admin,
    )
  ).b.id;
  check(!!A && !!B, "two separate members");
  const a = await login("A_test", "android_phone", "a-phone"),
    b = await login("B_test", "android_phone", "b-phone"),
    tv = await login("B_test", "android_tv", "b-tv"),
    pad = await login("B_test", "ios_pad", "b-pad");
  check([a, b, tv, pad].every(x => x.accessToken && x.refreshToken), "native login for VIP devices");
  check(
    (await call("/api/v2/admin/users", "GET", undefined, b.accessToken))
      .status === 403,
    "member cannot list users",
  );
  check(
    (
      await call(
        "/api/v2/admin/users/" + first.b.id,
        "PATCH",
        { enabled: false },
        admin,
      )
    ).status === 403,
    "sole administrator cannot be disabled by member administration",
  );
  check(
    (
      await call(
        "/api/v2/admin/custom-lines",
        "POST",
        {
          site: {
            name: "Nested secret test",
            type: 1,
            api: "https://media.example.invalid/api",
            ext: { headers: { Authorization: "synthetic-only" } },
          },
        },
        admin,
      )
    ).status === 400,
    "unpublishable nested headers rejected",
  );
  const custom = (
    await call(
      "/api/v2/admin/custom-lines",
      "POST",
      {
        site: {
          name: "Synthetic",
          type: 1,
          api: "https://media.example.invalid/api",
        },
      },
      admin,
    )
  ).b.id;
  check(!!custom, "create publishable non-secret custom line");
  check(
    (
      await call(
        "/api/v2/me/selections",
        "PATCH",
        {
          modeRevision: 0,
          items: [{ category: "custom_lines", itemId: custom, enabled: false }],
        },
        b.accessToken,
      )
    ).status === 409,
    "cannot edit followed item",
  );
  check(
    (
      await call(
        "/api/v2/me/follow",
        "PUT",
        {
          modeRevision: 0,
          scope: "item",
          category: "custom_lines",
          itemId: custom,
          follow: false,
        },
        b.accessToken,
      )
    ).status === 200,
    "VIP opts a single item out",
  );
  check(
    (
      await call(
        "/api/v2/me/selections",
        "PATCH",
        {
          modeRevision: 1,
          items: [{ category: "custom_lines", itemId: custom, enabled: false }],
        },
        b.accessToken,
      )
    ).status === 200,
    "personal selection updated",
  );
  check(
    (
      await call(
        "/api/v2/me/selections",
        "PATCH",
        {
          modeRevision: 2,
          items: [{ category: "custom_lines", itemId: custom, enabled: false }],
        },
        b.accessToken,
      )
    ).b.unchanged === true,
    "unchanged write does not reset publish window",
  );
  check(
    (
      await call(
        "/api/v2/me/selections",
        "PATCH",
        {
          modeRevision: 0,
          items: [{ category: "custom_lines", itemId: custom, enabled: true }],
        },
        b.accessToken,
      )
    ).status === 409,
    "stale revision rejected",
  );
  for (const who of [a, b])
    check(
      (
        await call(
          "/api/v2/me/subscription/generate",
          "POST",
          {},
          who.accessToken,
        )
      ).status === 200,
      "publish snapshot",
    );
  const cfg = await call(
    "/api/v2/me/subscription/config",
    "GET",
    undefined,
    a.accessToken,
  );
  check(cfg.b.sites?.length === 1, "A has public line");
  const stored = await db.prepare(
    "SELECT c.body FROM snapshots s JOIN targets t ON t.id=s.target_id AND t.published=s.revision " +
    "JOIN catalog_chunks c ON c.object_key=s.object_key WHERE t.id='default' ORDER BY c.part",
  ).all();
  check(stored.results.map(r => r.body).join("") === JSON.stringify(cfg.b),
    "default snapshot bytes are stored in D1 without an object bucket");
  // Simulate a legacy pointer with no bound bucket and no local body.
  const orphanKey = await db.prepare(
    "SELECT object_key FROM snapshots s JOIN targets t ON t.id=s.target_id AND t.published=s.revision WHERE t.id='default'"
  ).first("object_key");
  await db.prepare("DELETE FROM catalog_chunks WHERE object_key=?").bind(orphanKey).run();
  const recovered = await call("/api/v2/me/subscription/config", "GET", undefined, a.accessToken);
  check(recovered.status===200 && recovered.headers.get("etag")===cfg.headers.get("etag") &&
    JSON.stringify(recovered.b)===JSON.stringify(cfg.b) &&
    (await db.prepare("SELECT body FROM catalog_chunks WHERE object_key=? AND part=0").bind(orphanKey).first("body"))===JSON.stringify(cfg.b),
    "a missing legacy snapshot is repaired with identical ETag and payload without a bucket");
  await db.prepare("UPDATE catalog_chunks SET body='damaged' WHERE object_key=?").bind(orphanKey).run();
  const rebuilt = await call("/api/v2/me/subscription/config", "GET", undefined, a.accessToken);
  check(rebuilt.status===200 && JSON.stringify(rebuilt.b)===JSON.stringify(cfg.b),
    "damaged chunks cannot be sent under a published ETag");
  check(
    (
      await call(
        "/api/v2/me/subscription/config",
        "GET",
        undefined,
        b.accessToken,
      )
    ).b.sites?.length === 0,
    "B receives valid empty list",
  );
  const link = new URL(
    (await call("/api/v2/me/subscription/rotate", "POST", {}, a.accessToken)).b
      .url,
  ).pathname;
  check(
    (
      await call(link, "GET", undefined, undefined, {
        "If-None-Match": cfg.headers.get("etag"),
      })
    ).status === 304,
    "authenticated ETag recognized",
  );
  await call("/api/v2/me/subscription/rotate", "POST", {}, a.accessToken);
  check(
    (
      await call(link, "GET", undefined, undefined, {
        "If-None-Match": cfg.headers.get("etag"),
      })
    ).status === 401,
    "revocation beats cached ETag",
  );
  {
    const path = "/api/v2/me/series-schedule";
    const read = (who, headers) => call(path, "GET", undefined, who.accessToken, headers);
    const save = (who, items, rev) => call(path, "PATCH", {items}, who.accessToken,
      rev == null ? {} : {"If-Match": '"' + rev + '"'});
    const item = {title:"周更测试",days:65,year:"2026",site:"ct_fixture",vod:"8921"};
    check((await read(b)).b.revision === 0 && (await save(b,[item])).status === 428,
      "empty account schedule requires an initial revision");
    check((await save(b,[item],0)).b.revision === 1 &&
      (await read(tv)).b.items?.[0].days === 65 && (await read(a)).b.items?.length === 0,
      "phone schedule reaches TV, isolated by owner");
    check((await read(tv,{"If-None-Match":'"1"'})).status === 304 &&
      (await save(tv,[],0)).status === 412 && (await read(pad)).b.items?.[0].days === 65,
      "cached schedule, stale write and iPad read");
    for (const invalid of [[item,item],[{...item,days:128}],[{...item,watched:3}],
      [{...item,vod:"https://video.invalid"}],[{...item,history:[]}],[{...item,site:undefined}]]) {
      check((await save(b, invalid, 1)).status === 400,"reject invalid fields in schedule");
    }
    check((await save(tv,[],1)).b.revision === 2 && !(await read(b)).b.items.length,
      "removing a title on TV reaches the phone");
    const ios = await login("B_test", "ios_phone", "b-ios");
    const windows = await login("B_test", "windows", "b-windows");
    check((await save(ios,[item],2)).b.revision === 3 &&
      (await read(pad)).b.items?.[0].days === 65 && (await save(pad,[],2)).status === 412 &&
      (await save(pad,[],3)).b.revision === 4 && (await read(ios)).b.items.length === 0,
      "iPhone and iPad share schedule revisions");
    check((await read(windows)).b.revision === 4 && (await save(windows,[item],3)).status === 412 &&
      (await save(windows,[item],4)).b.revision === 5 && (await read(ios)).b.items?.[0].days === 65,
      "Windows sees the iPad revision, stale edits fail and iPhone sees the next save");
  }
  for (const [who, speed] of [
    [b, 1.25],
    [tv, 1.25],
  ]) {
    const r = await call(
      "/api/v2/me/settings/bootstrap",
      "POST",
      {
        fields: {
          playbackSpeed: who === b ? 1.25 : 1,
          videoEngine: who === b ? "exo" : "mpv",
        },
      },
      who.accessToken,
    );
    check(
      r.b.fields?.playbackSpeed === speed,
      "first device / inherited preferences",
    );
  }
  check(
    (
      await call(
        "/api/v2/me/settings/android_tv",
        "PATCH",
        { playbackSpeed: 1.5 },
        tv.accessToken,
        { "If-Match": '"1"' },
      )
    ).status === 200,
    "TV profile update",
  );
  await call(
    "/api/v2/me/settings/android_phone",
    "PATCH",
    { playbackSpeed: 1.75 },
    b.accessToken,
    { "If-Match": '"1"' },
  );
  check(
    (await call("/api/v2/me/settings/bootstrap", "POST", {}, pad.accessToken)).b
      .fields?.playbackSpeed === 1.75,
    "new iPad copies current first-device profile",
  );
  check(
    (
      await call(
        "/api/v2/me/settings/android_tv",
        "GET",
        undefined,
        tv.accessToken,
      )
    ).b.fields.playbackSpeed === 1.5,
    "TV copy stays independent",
  );
  const ticket = await call("/api/v2/pair-tickets", "POST", {}, tv.accessToken);
  check(!!ticket.b.code, "TV creates ticket");
  check(
    (
      await call(
        "/api/v2/pairs",
        "POST",
        { code: ticket.b.code },
        a.accessToken,
      )
    ).status === 409,
    "cross-account pairing rejected",
  );
  const pair = await call(
    "/api/v2/pairs",
    "POST",
    { code: ticket.b.code },
    b.accessToken,
  );
  check(!!pair.b.id, "mobile claims pair");
  check(
    (
      await call(
        "/api/v2/pairs/" + pair.b.id + "/confirm",
        "POST",
        { accept: true },
        tv.accessToken,
      )
    ).status === 200,
    "TV confirms",
  );
  const payload = {
    messageId: "sample-1",
    targetDeviceId: tv.deviceId,
    publishedRevision: 1,
    lineId: custom,
    vodId: "42",
    groupId: "fixture",
    episodeId: "ep3",
    positionMs: 95000,
  };
  check(
    (await call("/api/v2/pushes", "POST", payload, b.accessToken)).status ===
      200,
    "queue episode reference",
  );
  const claim = (await call("/api/v2/pushes/claim", "POST", {}, tv.accessToken))
    .b.message;
  check(claim?.positionMs === 95000, "TV receives episode and position");
  check(
    (
      await call(
        "/api/v2/pushes/sample-1/ack",
        "POST",
        { status: "rejected", lease: claim.lease },
        tv.accessToken,
      )
    ).status === 200,
    "TV rejects without replacing playback",
  );
  check(
    (await call("/api/v2/pushes/sample-1", "GET", undefined, b.accessToken)).b
      .status === "rejected",
    "sender sees TV rejection",
  );
  check(
    (await db.prepare("SELECT payload FROM pushes WHERE id='sample-1'").first())
      .payload === null,
    "terminal payload erased",
  );
  const trial = (url, token = admin) => call("/api/v2/admin/feeds/preview", "POST",
    { url, denylist: "Blocked" }, token);
  check((await trial(tvDraft, null)).status === 401 && (await trial(tvDraft, b.accessToken)).status === 403 &&
    tvHits.length === 0, "only administrators can request a draft feed preview");
  const tvTrial = await trial(tvDraft);
  assert.deepEqual(tvHits, tvChain);
  check(tvTrial.status === 200 && tvTrial.b.counts?.blacklist === 1 && tvTrial.b.kept.join() === "Allowed Alpha",
    "TVBox preview canonicalizes an IDN and path, retains headers across redirects and nested feeds, and reads mislabeled JSON");
  const portal = (scenario) => trial("http://仓库.example.invalid/portal-" + scenario);
  tvHits.length = 0;
  const primary = await portal("good");
  assert.deepEqual(tvHits, tvChain);
  check(primary.status === 200 && primary.b.kept.join() === "Allowed Alpha",
    "a unique same-host primary copy button resolves the full TVBox URL, including port and path");
  tvHits.length = 0;
  for (const scenario of ["ambiguous", "foreign", "script"]) {
    const rejected = await portal(scenario);
    check(rejected.status === 422 && rejected.b.error === "feed_html" && tvHits.length === 0,
      "do not follow " + scenario + " directory entries");
  }
  for (const path of ["json-only", "web-first"]) {
    const ordinary = await trial("https://cms.example.invalid/" + path);
    assert.deepEqual(fallbackHits.splice(0), [true, false]);
    check(ordinary.status === 200 && ordinary.b.kept.join() === "Allowed Alpha",
      "ordinary JSON fallback after " + (path === "json-only" ? "HTTP 406" : "an HTML response"));
  }
  const batch = await trial("https://cms.example.invalid/batch");
  check(batch.status === 200 && batch.b.counts?.raw === 155 && batch.b.counts.keep === 155 &&
    batch.b.kept[154] === "item-154", "synthetic 155-site Base64 feed retains keys, string types and order");
  const page = await trial("https://cms.example.invalid/download");
  check(page.status === 422 && page.b.error === "feed_html" && !JSON.stringify(page.b).includes("fixture-download"),
    "HTML with embedded JSON is rejected without disclosing upstream content");
  check((await db.prepare("SELECT (SELECT COUNT(*) FROM feeds) + (SELECT COUNT(*) FROM runs) + " +
    "(SELECT COUNT(*) FROM catalog_chunks WHERE object_key LIKE 'feed-cache/%') AS n").first()).n === 0,
    "previewing a draft creates no feed, job or cached body");
  const feed = (
    await call(
      "/api/v2/admin/feeds",
      "POST",
      {
        name: "Fixture feed",
        url: "http://192.0.2.10:8080/catalog",
        denylist: "Blocked",
      },
      admin,
    )
  ).b.id;
  check(!!feed, "HTTP feed accepts an IPv4 address and custom port without a domain list");
  const feedPath = "/api/v2/admin/feeds/" + feed;
  const detail = await call(feedPath, "GET", undefined, admin);
  check(detail.status === 200 && detail.b.url === "http://192.0.2.10:8080/catalog" &&
    detail.b.name === "Fixture feed" && detail.b.denylist === "blocked" &&
    !("url_cipher" in detail.b) && detail.headers.get("cache-control")?.includes("no-store"),
    "administrator receives the original feed URL and filters in a non-cacheable edit response");
  check((await call(feedPath, "GET", undefined, b.accessToken)).status === 403 &&
    (await call(feedPath)).status === 401, "feed URL is restricted to administrators");
  check((await call(feedPath + "-missing", "GET", undefined, admin)).status === 404,
    "missing feed edit returns 404");
  const feedList = await call("/api/v2/admin/feeds", "GET", undefined, admin);
  check(feedList.b.every(row => !("url" in row) && !("url_cipher" in row)),
    "feed listing does not expose addresses");
  for (let i = 0; i < 100; i++) {
    if (
      (
        await db
          .prepare(
            "SELECT count(*) n FROM runs WHERE feed_id=? AND status='success'",
          )
          .bind(feed)
          .first()
      ).n
    )
      break;
    await new Promise((r) => setTimeout(r, 120));
  }
  const before = await db
    .prepare("SELECT id,payload FROM lines WHERE feed_id=? ORDER BY id")
    .bind(feed)
    .all();
  const cached = await db.prepare(
    "SELECT object_key,body FROM catalog_chunks WHERE object_key LIKE 'feed-cache/%' ORDER BY part",
  ).all();
  check(cached.results.length > 0 && !JSON.stringify(cached.results).includes("192.0.2.10") &&
    !cached.results.map(r => r.body).join("").includes("Allowed Alpha"),
    "D1 replay cache uses an opaque key and encrypted contents");
  const draft = await call("/api/v2/admin/feeds/" + feed + "/preview", "POST",
    { url: "https://cms.example.invalid:8443/draft", allowlist: "秒播", denylist: "网盘，短剧" }, admin);
  check(draft.b.counts?.sensitive === 0 && draft.b.counts.blacklist === 1 &&
    draft.b.counts.not_whitelisted === 1 && draft.b.kept.join() === "秒播 A",
    "draft preview follows IPv4 child and IPv6 redirect on custom ports and filters HTTP plugins");
  fixtureSites[0].name = "Allowed preview-only";
  const preview = await call(
    "/api/v2/admin/feeds/" + feed + "/preview",
    "POST",
    {},
    admin,
  );
  check(
    preview.b.counts?.blacklist === 1 && preview.b.kept.length === 1,
    "preview runs the same filter without registering excluded entries",
  );
  check(
    JSON.stringify(before.results) ===
      JSON.stringify(
        (
          await db
            .prepare("SELECT id,payload FROM lines WHERE feed_id=? ORDER BY id")
            .bind(feed)
            .all()
        ).results,
      ),
    "preview does not mutate managed lines",
  );
  const awaitRun = async (runId, expectedError) => {
    assert.ok(runId);
    for (let i = 0; i < 140; i++) {
      const state = (
        await call(
          "/api/v2/admin/runs/" + runId,
          "GET",
          undefined,
          admin,
        )
      ).b;
      if (state.status === "success") {
        assert.ok(!expectedError, "a failed feed must not be accepted as an empty configuration");
        return JSON.parse(state.counts);
      }
      if (expectedError && state.error === expectedError) return;
      await new Promise((r) => setTimeout(r, 150));
    }
    throw Error("fixture refresh timeout");
  };
  const refresh = async (expectedError, path = feedPath) => {
    const run = await call(path + "/refresh", "POST", {}, admin);
    check(run.status === 202, "refresh handed to real Queue");
    return awaitRun(run.b.runId, expectedError);
  };
  await refresh();
  const original = await db
    .prepare("SELECT id FROM lines WHERE feed_id=?")
    .bind(feed)
    .first();
  check(!!original?.id, "accepted line reconciled");
  fixtureSites[0].name = "Allowed Alpha renamed";
  await refresh();
  check(
    (
      await db
        .prepare("SELECT id FROM lines WHERE feed_id=?")
        .bind(feed)
        .first()
    ).id === original.id,
    "rename retains existing public key",
  );
  const unchangedHits = revalidationHits;
  const ruleEdit = await call(
    "/api/v2/admin/feeds/" + feed,
    "PATCH",
    { denylist: "Alpha" },
    admin,
  );
  check(ruleEdit.b.runId, "rule edit queued with new config revision");
  await refresh();
  const reapplied = await db
    .prepare("SELECT name FROM lines WHERE feed_id=?")
    .bind(feed)
    .all();
  check(
    revalidationHits > unchangedHits &&
      reapplied.results.length === 1 &&
      reapplied.results[0].name === "Blocked Beta",
    "new blacklist refilters previous unfiltered body after upstream 304",
  );
  fixtureSites.push({
    key: "synthetic-credential-marker",
    name: "Private test origin",
    api: "https://media.example.invalid/private",
    type: 1,
    headers: { Authorization: "test-placeholder" },
  });
  const sensitivePreview = await call(
    "/api/v2/admin/feeds/" + feed + "/preview",
    "POST",
    {},
    admin,
  );
  check(
    sensitivePreview.b.counts.sensitive === 1 &&
      !JSON.stringify(sensitivePreview.b).includes("test-placeholder"),
    "a private source is isolated, not silently copied or allowed to block public entries",
  );
  catalogIsHtml = true;
  await refresh("feed_html");
  check((await db.prepare("SELECT name FROM lines WHERE feed_id=?").bind(feed).first())?.name === "Blocked Beta",
    "a download page during queued refresh preserves the previous managed line");
  catalogIsHtml = false;
  fixtureSites = [];
  await refresh();
  check(
    (
      await db
        .prepare("SELECT COUNT(*) n FROM lines WHERE feed_id=?")
        .bind(feed)
        .first()
    ).n === 0,
    "source removal reconciled without deleting custom lines",
  );
  {
    const feeds = "/api/v2/admin/feeds";
    const request = async (path, method, data) => (await call(path, method, data, admin)).b;
    const legacy = { url: mixedFeedUrl, allowlist: "电影", denylist: "禁,新闻" };
    const defaults = await request(feeds + "/preview", "POST", legacy);
    check(defaults.vod.kept.join() === "电影" && defaults.live.kept.join() === "新闻,禁Ｂ,禁Ｂ 高清,禁Ａ" &&
      defaults.live.counts.pinned === 0, "old VOD lists leave safe live sources unfiltered by default");
    const rules = { ...legacy, includeList: "禁a", liveAllowlist: "新闻", liveDenylist: "禁,电影", liveIncludeList: "禁b" };
    const pinned = await request(feeds + "/preview", "POST", {
      ...rules, includeList: "禁a，私密点播", liveIncludeList: "禁b\n私密直播",
    });
    check(pinned.vod.kept.join() === "电影,禁Ａ" && pinned.live.kept.join() === "新闻,禁Ｂ" &&
      pinned.vod.counts.pinned === 1 && pinned.live.counts.pinned === 1 &&
      pinned.vod.excluded.some(x => x.name === "禁Ａ 高清" && x.reason === "blacklist") &&
      pinned.live.excluded.some(x => x.name === "禁Ｂ 高清" && x.reason === "blacklist"),
      "exact normalized pins override both lists without matching substrings or crossing categories");
    check(pinned.counts.raw === 10 && pinned.counts.keep === 4 && pinned.counts.pinned === 2 &&
      pinned.kept.length === 4 && pinned.excluded.length === 6 && pinned.counts.sensitive === 2 &&
      !JSON.stringify(pinned).includes("fixture-private"),
      "pins are part of kept counts and cannot expose a header or a private playlist address");
    const saved = await request(feeds, "POST", { ...rules, name: "Mixed feed rules" });
    const path = feeds + "/" + saved.id;
    const created = await awaitRun(saved.runId);
    const stored = await request(path, "GET");
    check(Object.entries(rules).every(([k,v]) => stored[k] === v) &&
      created.after === 4 && created.vod.pinned === 1 && created.live.pinned === 1,
      "create and edit detail preserve both rule sets and expose separate queued counts");
    if (!measureBaseline) await checkCatalogBackup(admin, b, saved.id);
    const savedPreview = await request(path + "/preview", "POST", {});
    assert.deepEqual(savedPreview.vod.kept, pinned.vod.kept);
    assert.deepEqual(savedPreview.live.kept, pinned.live.kept);
    const override = await request(path + "/preview", "POST", { liveAllowlist: "其他" });
    check(override.live.kept.join() === "禁Ｂ" && override.live.counts.not_whitelisted === 1 &&
      override.vod.kept.join() === "电影,禁Ａ", "a draft live whitelist affects only unpinned live rows");
    const replayHits = revalidationHits;
    const patched = await request(path, "PATCH", { includeList: "", liveIncludeList: "禁a" });
    const edited = await awaitRun(patched.runId);
    const again = await refresh(undefined, path);
    const rows = (await db.prepare("SELECT name,payload FROM lines WHERE feed_id=? ORDER BY ordinal")
      .bind(saved.id).all()).results;
    check(revalidationHits > replayHits && edited.vod.pinned === 0 && edited.live.pinned === 1 &&
      again.after === 3 && again.added === 0 && again.changed === 0 && again.removed === 0 &&
      rows.map(x => x.name).join() === "电影,新闻,禁Ａ" && JSON.parse(rows[2].payload).url.endsWith("/3.m3u"),
      "clearing a VOD pin and switching a live pin refilters cached input and survives manual refresh");
    await request(path, "DELETE");
  }
  for (const path of ["/api/v2/admin/danmu", "/api/v2/me/danmu-provider", "/api/v2/danmu/search?title=Fixture", "/api/v2/danmu/comments/3"])
    check((await call(path, "GET", undefined, admin)).status === 404, "danmu route removed: " + path);
  check((await call("/api/v2/danmu/match", "POST", {}, admin)).status === 404, "danmu match removed");
  check((await call("/api/v2/me/capabilities", "GET", undefined, b.accessToken)).b.danmu === false, "danmu capability disabled");
  const mr = (await call("/api/v2/me", "GET", undefined, b.accessToken)).b
    .modeRevision;
  const same = {
    modeRevision: mr,
    items: [{ category: "custom_lines", itemId: custom, enabled: true }],
  };
  const beforeRace = (
    await db
      .prepare("SELECT revision FROM targets WHERE id=?")
      .bind("user:" + B)
      .first()
  ).revision;
  const raced = await Promise.all([
    call("/api/v2/me/selections", "PATCH", same, b.accessToken),
    call("/api/v2/me/selections", "PATCH", same, b.accessToken),
  ]);
  check(
    raced
      .map((r) => r.status)
      .sort()
      .join(",") === "200,409",
    "same revision concurrent writes have exactly one winner [" +
      raced.map((r) => r.status + ":" + (r.b.error || "ok")).join(",") +
      "]",
  );
  check(
    (
      await db
        .prepare("SELECT revision FROM targets WHERE id=?")
        .bind("user:" + B)
        .first()
    ).revision ===
      beforeRace + 1,
    "losing write produces no version or outbox side effect",
  );
  check(
    (await db.prepare("SELECT count(*) n FROM mutation_guards").first()).n ===
      0,
    "transaction guards never leak",
  );
  const fresh = (
    await call("/api/v2/auth/refresh", "POST", { refreshToken: b.refreshToken })
  ).b;
  check(!!fresh.accessToken, "refresh rotation");
  check(
    (
      await call("/api/v2/auth/refresh", "POST", {
        refreshToken: b.refreshToken,
      })
    ).status === 401,
    "old refresh rejected",
  );
  check(
    (await call("/api/v2/me", "GET", undefined, fresh.accessToken)).status ===
      401,
    "old refresh invalidates family",
  );
  const isolatedEngine = await login("B_test", "android_tv", "b-tv-capability");
  const tvprefs = await call(
    "/api/v2/me/settings/android_tv",
    "GET",
    undefined,
    isolatedEngine.accessToken,
  );
  check(
    tvprefs.b.fields.videoEngine === "mpv" &&
      tvprefs.b.fields.gestures === undefined,
    "per-kind TV engine independent, phone gestures not copied",
  );
  const padprefs = await call(
    "/api/v2/me/settings/ios_pad",
    "GET",
    undefined,
    pad.accessToken,
  );
  check(
    padprefs.b.fields.videoEngine === "auto" &&
      padprefs.b.fields.playbackSpeed === 1.75,
    "first new iPad copies portable fields, not Android decoder",
  );
  check(
    (
      await call(
        "/api/v2/me/settings/android_tv",
        "PATCH",
        { gestures: false },
        isolatedEngine.accessToken,
        { "If-Match": '"' + tvprefs.b.revision + '"' },
      )
    ).status === 400,
    "wrong-form-factor-only setting rejected",
  );
  const liveLine = (
    await db
      .prepare("SELECT id FROM lines WHERE kind='custom_lines' LIMIT 1")
      .first()
  ).id;
  const label = (
    await call(
      "/api/v2/admin/tags",
      "POST",
      { name: "SyntheticTag" },
      admin,
    )
  ).b.id;
  const mark = (list, operation) =>
    call(
      "/api/v2/admin/lines/tags/batch",
      "POST",
      { lineIds: list, tagIds: [label], operation },
      admin,
    );
  check(
    (await mark([liveLine], "add")).status === 200 &&
      !!(await db
        .prepare("SELECT 1 FROM line_tags WHERE line_id=? AND tag_id=?")
        .bind(liveLine, label)
        .first()),
    "batch tags add to existing catalog row",
  );
  check(
    (await mark([liveLine, "missing-id"], "remove")).status === 409 &&
      !!(await db
        .prepare("SELECT 1 FROM line_tags WHERE line_id=? AND tag_id=?")
        .bind(liveLine, label)
        .first()),
    "mixed stale batch preserves all tags",
  );
  check(
    (await mark([liveLine], "remove")).status === 200 &&
      !(await db
        .prepare("SELECT 1 FROM line_tags WHERE line_id=? AND tag_id=?")
        .bind(liveLine, label)
        .first()),
    "batch tags remove succeeds",
  );
  const renTag = await call(
    "/api/v2/admin/tags",
    "POST",
    { name: "QA tag before rename" },
    admin,
  );
  const testTagId = renTag.b.id;
  const renamedTag = await call(
    "/api/v2/admin/tags/" + testTagId,
    "PATCH",
    { name: "QA tag after rename" },
    admin,
  );
  const allTagDefs = await call(
    "/api/v2/admin/tags",
    "GET",
    undefined,
    admin,
  );
  check(
    renamedTag.status === 200 &&
      allTagDefs.b.some(
        (x) => x.id === testTagId && x.name === "QA tag after rename",
      ),
    "tag rename preserves identity",
  );
  const tagViewer = await login("B_test", "android_phone", "tags-vip");
  check(
    (
      await call(
        "/api/v2/admin/tags/" + testTagId,
        "DELETE",
        undefined,
        tagViewer.accessToken,
      )
    ).status === 403,
    "VIP cannot delete tag definitions",
  );
  check(
    (
      await call(
        "/api/v2/admin/tags/" + testTagId,
        "DELETE",
        undefined,
        admin,
      )
    ).status === 200 &&
      !(
        await call("/api/v2/admin/tags", "GET", undefined, admin)
      ).b.some((x) => x.id === testTagId),
    "admin deletion removes only tag definition",
  );
  const freshPwd = "changed-only-" + randomBytes(16).toString("hex");
  const anew = await login("A_test", "android_phone", "a-change");
  check(
    (
      await call(
        "/api/v2/me/password",
        "POST",
        { currentPassword: pw, newPassword: freshPwd },
        anew.accessToken,
      )
    ).b.requiresLogin === true &&
      (await call("/api/v2/me", "GET", undefined, anew.accessToken)).status ===
        401,
    "self password change revokes prior sessions",
  );
  const probeSite = {name:"Bulk guard",type:1,api:"https://media.example.invalid/bulk-guard"};
  const previewSite = await call("/api/v2/admin/sites/import", "POST", {sites:[probeSite]}, admin);
  check(previewSite.status === 200 && previewSite.b.created === 0 && previewSite.b.results[0].status === "ready",
    "bulk import defaults to dry-run");
  await call("/api/v2/admin/sites/import", "POST", {sites:[probeSite],dryRun:false}, admin);
  const savedSite = (await call("/api/v2/admin/sites","GET",undefined,admin)).b.find(x=>x.name===probeSite.name);
  check(!!savedSite?.id, "bulk import commits only with explicit dryRun false");
  const mixed = await call("/api/v2/admin/sites/delete-batch", "POST", {ids:[savedSite.id,"stale-id"]}, admin);
  check(mixed.status === 409 && mixed.b.error === "catalog_changed" &&
      (await call("/api/v2/admin/sites","GET",undefined,admin)).b.some(x=>x.id===savedSite.id),
    "mixed bulk deletion preserves all current sites");
  await call("/api/v2/admin/sites/delete-batch", "POST", {ids:[savedSite.id]}, admin);
  if (process.argv.includes("--capacity")) {
    const { capacity } = await import("./capacity.mjs");
    await capacity({ db, call, login });
  }
  const { checkCatalogControls } = await import("./catalog-controls.mjs");
  await checkCatalogControls({ call, check, db, admin, vip: await login("B_test","windows","catalog-controls-member") });
  if (process.argv.includes("--browser")) {
    const { chromium } = await import("playwright-core");
    const browser = await chromium.launch({ channel: process.env.CLOUDTV_BROWSER_CHANNEL || "msedge", headless: true });
    try {
      const { checkProductionBrowser } = await import("./browser-production.mjs");
      await checkProductionBrowser({ browser, makeFixture, applyMigrations, db, root, call, check, pw, bootstrap, admin,
        seedFixture: () => {
          fixtureSites = [{key:"browser-start",name:"首轮采集线路",type:1,api:"https://media.example.invalid/browser-initial"}];
        },
        swapFixture: () => {
          fixtureSites.push({key:"browser-refresh",name:"更新线路验收",type:1,api:"https://media.example.invalid/browser-refresh"});
        },
      });
    } finally { await browser.close(); }
  }
  if(measureBaseline){
    const {mkdir,writeFile}=await import("node:fs/promises");await mkdir("artifacts",{recursive:true});
    await writeFile("artifacts/library-existing-baseline.json",JSON.stringify(Object.fromEntries(baselineMetrics),null,2));
  }
  console.log("Verified", checks, "checks; simulated identities only.");
} finally {
  await mf.dispose();
}
