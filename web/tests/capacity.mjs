import assert from "node:assert/strict";
import { writeFile, mkdir } from "node:fs/promises";
// Local synthetic D1/Queues/DO only. No legacy user, secret or remote binding is used.
export async function capacity({ db, call, login }) {
  const statement = (s, ...params) =>
    db
      .prepare(s)
      .bind(...params)
      .run();
  const range = (n) => Array.from({ length: n }, (_, i) => i);
  const feed = range(20).map((i) => ({ id: "cap-feed-" + i, n: i })),
    tv = range(10).map((i) => ({ id: "cap-tv-" + i, n: i })),
    // A_test and B_test are VIPs. Count the Web-only administrator separately.
    users = range(98).map((i) => ({ id: "cap-user-" + i, n: i }));
  await statement(
    "INSERT INTO users(id,username,role,password_hash,created_at) SELECT json_extract(j.value,'$.id'),json_extract(j.value,'$.id'),'vip',u.password_hash,? FROM json_each(?) j,users u WHERE u.username='B_test'",
    Date.now(),
    JSON.stringify(users),
  );
  await statement(
    "INSERT INTO category_defaults SELECT u.id,c.value,CASE WHEN CAST(substr(u.id,10) AS INTEGER) BETWEEN 10 AND 19 THEN 0 ELSE 1 END FROM users u,json_each(?) c WHERE u.id LIKE 'cap-user-%'",
    JSON.stringify(["feeds", "subscription_lines", "custom_lines", "sites"]),
  );
  await statement(
    "INSERT INTO devices(id,user_id,installation,kind,last_seen) SELECT json_extract(value,'$.id'),'cap-user-'||json_extract(value,'$.n'),'sim-'||json_extract(value,'$.id'),'android_tv',? FROM json_each(?)",
    Date.now(),
    JSON.stringify(tv),
  );
  await statement(
    "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist,enabled) SELECT json_extract(value,'$.id'),json_extract(value,'$.id'),'synthetic-no-network','','',1 FROM json_each(?)",
    JSON.stringify(feed),
  );
  for (const f of feed) {
    const data = range(100).map((i) => ({
      key: f.id + "-" + i,
      name: "Synthetic " + f.n + "/" + i,
      type: 1,
      // Distinct playback endpoints keep the published load at 2,000 lines after deduplication.
      api: "https://synthetic.example.invalid/catalog/" + f.n + "/" + i,
    }));
    await statement(
      "INSERT INTO lines(id,kind,feed_id,identity,name,payload,ordinal) SELECT json_extract(value,'$.key'),'subscription_lines',?,json_extract(value,'$.key'),json_extract(value,'$.name'),value,key FROM json_each(?)",
      f.id,
      JSON.stringify(data),
    );
  }
  for (const i of range(20)) {
    const id = "cap-user-" + i;
    await statement(
      "INSERT INTO feed_flags SELECT ?,id,1 FROM feeds WHERE id LIKE 'cap-feed-%' AND (? OR id='cap-feed-0')",
      id,
      i >= 10 ? 1 : 0,
    );
    await statement(
      "INSERT INTO line_flags SELECT ?,id,1 FROM lines WHERE feed_id LIKE 'cap-feed-%' AND (? OR id='cap-feed-0-0')",
      id,
      i >= 10 ? 1 : 0,
    );
  }
  const who = await login("cap-user-0", "android_phone", "cap-phone");
  assert.ok(who.accessToken);
  assert.equal(who.user.role, "vip");
  assert.equal((await db.prepare(
    "SELECT count(*) n FROM devices d JOIN users u ON u.id=d.user_id WHERE u.role!='vip'",
  ).first()).n, 0, "all capacity devices belong to VIP accounts");
  const api = async (path, method, body) => {
    const r = await call(path, method, body, who.accessToken);
    assert.equal(
      r.status,
      200,
      JSON.stringify({ status: r.status, code: r.b?.error }),
    );
    return r.b;
  };
  const t0 = performance.now();
  const materialized = await api(
    "/api/v2/me/subscription/generate",
    "POST",
    {},
  );
  const manual = performance.now() - t0;
  assert.equal(materialized.revision, materialized.published);
  const id = "user:cap-user-0",
    count = async () =>
      Number(
        (
          await db
            .prepare("SELECT COUNT(*) AS n FROM snapshots WHERE target_id=?")
            .bind(id)
            .first()
        ).n,
      );
  const prior = await count();
  let mode = (await api("/api/v2/catalog", "GET")).modeRevision;
  const lat = [];
  for (let n = 0; n < 30; n++) {
    const t = performance.now(),
      v = await api("/api/v2/me/selections", "PATCH", {
        modeRevision: mode,
        items: [
          {
            category: "subscription_lines",
            itemId: "cap-feed-0-0",
            enabled: n % 2 !== 0,
          },
        ],
      });
    lat.push(performance.now() - t);
    mode = v.modeRevision ?? mode + 1;
  }
  const status = await api("/api/v2/me/subscription", "GET"),
    last = status.revision,
    deadline = Date.now() + 45000;
  assert.ok(last > materialized.revision);
  let stamp;
  while (Date.now() < deadline) {
    const row = await db
      .prepare(
        "SELECT created_at FROM snapshots WHERE target_id=? AND revision=?",
      )
      .bind(id, last)
      .first();
    if (row) {
      stamp = row.created_at;
      break;
    }
    await new Promise((r) => setTimeout(r, 150));
  }
  assert.ok(stamp, "no automatic published revision in 45s");
  assert.ok(
    stamp >= status.dueAt,
    "published before the 10-second quiet period",
  );
  assert.equal(
    await count(),
    prior + 1,
    "burst should create just one snapshot",
  );
  const stored = await db.prepare(
    "SELECT count(*) n,max(c.parts) parts,sum(length(CAST(c.body AS BLOB))) bytes " +
    "FROM snapshots s JOIN catalog_chunks c ON c.object_key=s.object_key WHERE s.target_id=? AND s.revision=?",
  ).bind(id, last).first();
  assert.ok(stored.n > 0 && stored.n === stored.parts, "published snapshot must have every D1 part");
  const downloaded = await api("/api/v2/me/subscription/config", "GET");
  const synthetic = downloaded.sites.filter((entry) => entry.key.startsWith("ct_cap-feed-"));
  assert.equal(synthetic.length, feed.length * 100, "publish all synthetic lines");
  assert.equal(new Set(synthetic.map((entry) => entry.api)).size, synthetic.length);
  assert.ok(stored.n > 1, "capacity fixture must exercise multiple D1 chunks");
  assert.equal(Buffer.byteLength(JSON.stringify(downloaded)), stored.bytes);
  const doc = {
    environment: "local Miniflare; not staging SLO",
    syntheticFeeds: 20,
    linesPerFeed: 100,
    syntheticClients: {
      usersTotal: Number(
        (await db.prepare("SELECT count(*) n FROM users WHERE role='vip'").first()).n,
      ),
      webAdministrators: Number((await db.prepare("SELECT count(*) n FROM users WHERE role='admin'").first()).n),
      partial: 10,
      independent: 10,
      simulatedTV: 10,
    },
    burstMutations: 30,
    automaticSnapshots: 1,
    snapshotBytes: stored.bytes,
    snapshotParts: stored.n,
    manualMilliseconds: Math.round(manual),
    p95SaveMs: Math.round(lat.sort((a, b) => a - b)[28]),
    publishMsFromLastChange: stamp - status.dueAt + 10000,
    stagingP95Proven: false,
  };
  assert.equal(doc.syntheticClients.usersTotal, 100);
  assert.equal(doc.syntheticClients.webAdministrators, 1);
  await mkdir("artifacts", { recursive: true });
  await writeFile("artifacts/capacity-last.json", JSON.stringify(doc, null, 2));
  console.log("CAPACITY " + JSON.stringify(doc));
}
