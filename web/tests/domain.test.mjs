import test from "node:test";
import assert from "node:assert/strict";
import {
  verdict,
  planRefresh,
  scopeItems,
  effective,
  summary,
  businessDay,
  isOriginAllowed,
} from "../worker/src/domain.mjs";
test("F01 NFKC blacklist precedes whitelist", () => {
  assert.equal(verdict("电影４Ｋ", "高清、4K", "测试"), "keep");
  assert.equal(verdict("高清测试", "高清", "测试"), "blacklist");
  assert.equal(verdict("纪录片", "4K", ""), "not_whitelisted");
});
test("F04 empty is success, malformed and conflicting keys cannot replace a source", () => {
  assert.deepEqual(
    planRefresh({ sites: [] }, "https://up.invalid/", "", "").kept,
    [],
  );
  assert.throws(() => planRefresh({}, "https://up.invalid/", "", ""));
  const site = { key: "x", name: "A", type: 1, api: "./cms" };
  assert.throws(() =>
    planRefresh(
      { sites: [site, { ...site, name: "B" }] },
      "https://up.invalid/a/",
      "",
      "",
    ),
  );
  const p = planRefresh(
    { spider: "./a.jar", sites: [site, site] },
    "https://up.invalid/a/",
    "",
    "",
  );
  assert.equal(p.kept.length, 1);
  assert.equal(p.kept[0].site.api, "https://up.invalid/a/cms");
  assert.equal(p.kept[0].site.jar, "https://up.invalid/a/a.jar");
});
test("R08 own child value survives a disabled parent", () => {
  const items = [
    { kind: "feeds", id: "a", enabled: false },
    { kind: "subscription_lines", id: "b", feedId: "a", enabled: false },
  ];
  const flags = new Map([["b", true]]);
  assert.deepEqual(effective(items, flags), []);
  items[0].enabled = true;
  assert.equal(effective(items, flags)[0].id, "b");
  assert.equal(summary(items, flags).global.mode, "partial");
  assert.equal(
    scopeItems(items, { scope: "category", category: "feeds", follow: false })
      .length,
    1,
  );
});
test("scheduled business day and approved public origin", () => {
  assert.equal(businessDay(Date.parse("2026-12-18T16:00:00Z")), "2026-12-19");
  assert.ok(
    isOriginAllowed("https://media.example.org/file", ["media.example.org"]),
  );
  assert.ok(!isOriginAllowed("https://127.0.0.1/", ["127.0.0.1"]));
});
