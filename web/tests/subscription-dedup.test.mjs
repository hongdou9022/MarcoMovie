import test from "node:test";
import assert from "node:assert/strict";
import { effective, emptyCounts, planRefresh, subscriptionBody, summary } from "../worker/src/domain.mjs";
import { appendLives } from "../worker/src/live.mjs";

const base = "https://source.invalid/pack/main.json";
const api = "https://source.invalid/pack/a";
const site = { name: "Original", api, type: 1 };
const plugin = { name: "CSP", type: 3, api: "csp_One", jar: "./player.jar" };
const stream = { name: "Live", url: api };
const publish = () => true;
const vod = (sites) => planRefresh({ sites }, base, "", "");
function live(lives, seen = new Set(), deny = "", pin = "") {
  const result = { counts: emptyCounts(), kept: [], excluded: [] };
  appendLives(result, { lives }, base, "", deny, publish, pin, seen);
  return result;
}

test("fallback aliases describe equal VOD configurations, never grants, live or arbitrary input", () => {
  const rows = [
    { id: "f", kind: "feeds", enabled: 0 },
    ...["a","b","c"].map(id => ({id,kind:"subscription_lines",feedId:id==="a"?"f":null,
      enabled:true,payload:{name:id,type:3,api:"csp_Exact",jar:id==="c"?"other":"same",ctAlternates:["ct_injected"]}})),
    {id:"d",kind:"custom_lines",enabled:true,payload:{name:"a",url:api,ctAlternates:["ct_injected"]}}
  ];
  const read = flags => JSON.parse(subscriptionBody(rows,new Map(flags)));
  const first=read([]);
  assert.deepEqual(first.sites.map(s=>[s.key,s.ctAlternates]),[["ct_b",["ct_a"]],["ct_c",undefined]]);
  assert.equal(first.lives[0].ctAlternates,undefined);
  const next=read([["f",true],["b",false]]);
  assert.deepEqual(next.sites[0].ctAlternates,["ct_b"]);
  assert.equal(next.sites[0].key,"ct_a");
  rows[2].payload.ext="different";
  assert.equal(read([]).sites[0].ctAlternates,undefined);
});

test("aliases only count after safety, blacklist, whitelist and exact inclusion checks", () => {
  const sites = ["Secret", "Blocked", "Absent", "Blocked pinned", "Allowed"].map((name) =>
    ({ ...site, key: name, name }));
  const result = planRefresh({ sites }, base, "Allowed", "Blocked",
    (entry) => entry.name !== "Secret", "Blocked pinned");
  assert.deepEqual(result.counts, {
    raw: 5, sensitive: 1, blacklist: 1, not_whitelisted: 1, pinned: 1, keep: 1, duplicate: 1,
  });
  assert.deepEqual(result.kept.map((row) => row.identity), ["key:Blocked pinned"]);
  assert.equal(JSON.stringify(result).includes("Secret"), false);
  assert.deepEqual(result.excluded.at(-1), { name: "Allowed", reason: "duplicate" });
  const streams = live([{ ...stream, name: "Blocked" }, { ...stream, name: "Blocked pinned" },
    { ...stream, name: "Allowed" }], new Set(), "Blocked", "Blocked pinned");
  assert.equal(streams.counts.pinned, 1);
  assert.equal(streams.counts.duplicate, 1);
  assert.equal(streams.kept[0].site.name, "Blocked pinned");
});

test("aliases may reuse a source key, conflicting definitions fail even when hidden", () => {
  const a = { ...plugin, key: "one", ext: { name: "n", key: 3 } };
  const b = { ...a, key: " one ", name: "Other", ext: { key: 3, name: "n" } };
  assert.equal(vod([a, b]).counts.duplicate, 1);
  assert.equal(vod([a, {...b, searchable:0, timeout:12}]).counts.duplicate, 1);
  for (const delta of [{ api: "csp_Two" }, { jar: "./other.jar" }, { ext: { key: 4, name: "n" } }])
    assert.throws(() => planRefresh({ sites: [a, { ...b, ...delta }] }, base, "", "Other"), /duplicate_key/);
  const one = { ...stream, key: "one" };
  assert.equal(live([one, { ...one, name: "Other", epg:"/other.xml" }]).counts.duplicate, 1);
  assert.throws(() => live([one, { ...one, ua: "Player" }]), /duplicate_key/);
});

test("canonical comparison preserves nested identifiers, value types, array order and plugin jars", () => {
  const jar = "https://source.invalid/pack/player.jar;md5;" + "a".repeat(32);
  const ext = { name: "n", config: { key: 1, order: ["a", "b"] } };
  const changed = { config: { order: ["a", "b"], key: 1 }, name: "n" };
  const cases = [
    { ext }, { ext: changed, jar: "https://source.invalid/pack/player.jar;MD5;" + "A".repeat(32) },
    { ext: { ...ext, name: "z" } }, { ext: { ...ext, config: { ...ext.config, key: "1" } } },
    { ext: { ...ext, config: { ...ext.config, order: ["b", "a"] } } },
    { ext, jar: "./other.jar" }, { ext, playerType: 2 }, { ext, api: "csp_Other" },
  ];
  const sites = cases.map((extra, i) => ({ ...plugin, key: "k" + i, name: "n" + i, jar, ...extra }));
  const result = vod(sites);
  assert.deepEqual(result.kept.map((row) => row.identity),
    ["key:k0", "key:k2", "key:k3", "key:k4", "key:k5", "key:k6", "key:k7"]);
  assert.deepEqual(result.kept[0].site.ext, ext);
});

test("direct HTTP ignores inherited jars and search metadata but keeps API, ext and type distinct", () => {
  for (const type of [0, 1, 4]) {
    const result = planRefresh({ spider: "./generic.jar", sites: [
      { ...site, type, api: "./a" },
      { ...site, type, api: "HTTPS://SOURCE.INVALID:443/pack/a", name: "Alias", key: "other",
        jar: "./unrelated.jar", timeout: 3, searchable: 0, filterable: 1, quickSearch: 0 },
      { ...site, type, ext: { ua: "custom" } }, { ...site, type, api: "./A" },
      { ...site, type: type === 0 ? 1 : 0 },
    ] }, base, "", "");
    assert.equal(result.counts.duplicate, 1);
    assert.equal(result.counts.keep, 4);
    assert.equal(result.kept[0].site.jar, "https://source.invalid/pack/generic.jar");
    assert.equal(result.kept[0].identity, "anonymous:" + JSON.stringify([type, api, null]));
  }
});

test("live aliases use the playlist, stream type and actual request headers", () => {
  const result = live([stream, { ...stream, name: "Alias", key: "different", type: 0,
    url: "./a", logo: "./icons", epg: "./epg", timeout: 15 },
    { ...stream, type: 1 }, { ...stream, ua: "Player" },
    { ...stream, referer: "/watch" }, { ...stream, origin: "/origin" }]);
  assert.equal(result.counts.duplicate, 1);
  assert.equal(result.counts.keep, 5);
  assert.equal(new Set(result.kept.map((row) => row.identity)).size, 5);
  assert.equal(live([stream]).kept[0].identity, "live:url:" + api);
});

test("anonymous variants have distinct stable identities when the source reorders them", () => {
  for (const [parse, variants] of [
    [vod, [plugin, { ...plugin, name: "Other", jar: "./other.jar" }]],
    [live, [stream, { ...stream, name: "Other", ua: "Player" }]],
  ]) {
    const ids = (list) => parse(list).kept.map((row) => row.identity);
    const keys = ids(variants);
    assert.equal(new Set(keys).size, 2);
    assert.deepEqual(keys, ids(variants.toReversed()).reverse());
  }
});

test("nested feed documents can share one refresh scope without suppressing another feed or type", () => {
  const seen = new Set();
  const doc = (name) => planRefresh({ sites: [{ ...site, name, key: "one" }] },
    base, "", "", publish, "", seen);
  assert.equal(doc("First").counts.keep, 1);
  assert.equal(doc("Alias").counts.duplicate, 1);
  assert.equal(live([stream], seen).counts.keep, 1);
  assert.equal(live([stream], seen).counts.duplicate, 1);
  assert.equal(vod([site]).counts.keep, 1);
  assert.equal(live([stream]).counts.keep, 1);
});

const feed = (id, ordinal) => ({ kind: "feeds", id, ordinal, enabled: true });
const line = (id, feedId, ordinal, payload, kind = "subscription_lines") => ({
  id, feedId, ordinal, kind, payload: JSON.stringify({ ...payload, key: "upstream-" + id, name: id }),
  enabled: true,
});
test("catalog and subscription choose the same first eligible row for default and personal switches", () => {
  const items = [
    line("later", "second", 0, { ...site, jar: "different.jar" }),
    line("backup", "first", 2, site), feed("second", 2), feed("first", 1),
    line("original", "first", 1, site), line("live", "first", 3, stream),
    line("tv", "second", 3, stream), line("disabled", null, 0, site, "custom_lines"),
  ];
  items.at(-1).enabled = false;
  const raw = JSON.stringify(items);
  for (const [switches, name, liveName] of [
    [[], "original", "live"], [[["original", false]], "backup", "live"],
    [[["first", false], ["original", true]], "later", "tv"],
    [[["disabled", true]], "disabled", "live"],
    [[["first", false], ["second", false]], null, null],
  ]) {
    const flags = new Map(switches);
    const selected = effective(items, flags);
    const config = JSON.parse(subscriptionBody(items, flags));
    assert.deepEqual(config.sites.map((v) => v.name), name ? [name] : []);
    assert.deepEqual(config.lives.map((v) => v.name), liveName ? [liveName] : []);
    assert.deepEqual([...config.sites, ...config.lives].map((v) => v.key),
      selected.map((item) => "ct_" + item.id));
    assert.deepEqual(config.parses, []);
    assert.equal(summary(items, flags).global.total, items.length);
  }
  assert.equal(JSON.stringify(items), raw);
});

test("manual and subscribed lines compete by existing priority, ties use id, metadata-only items stay visible", () => {
  const items = [feed("f", 0), line("z", "f", 1, site), line("a", null, 1, site, "sites"),
    line("c", null, 2, site, "custom_lines")];
  for (const rows of [items, items.toReversed()]) {
    assert.deepEqual(effective(rows, new Map()).map((item) => item.id), ["a"]);
    assert.deepEqual(effective(rows, new Map([["a", false]])).map((item) => item.id), ["z"]);
  }
  const partial = items.map(({ payload, ...entry }) => entry);
  assert.equal(effective(partial, new Map()).length, 3);
  assert.equal(summary(partial, new Map()).global.following, 4);
});
