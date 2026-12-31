import assert from "node:assert/strict";
import test from "node:test";
import { feedDocument } from "../worker/src/feed-document.mjs";

test("TVBox JSONC preserves quoted markers, URLs, escapes and commas", () => {
  const name = '中文 " // /*,} */';
  const api = "https://media.example.invalid/site";
  const doc = feedDocument('\ufeff// top\r\n{"sites":[{"name":' + JSON.stringify(name) +
    ',"api":"' + api + '", /* member */}, // line\n],}');
  assert.deepEqual(doc, { sites: [{ name, api, type: 1 }] });
  assert.deepEqual(feedDocument('{"sites":[]}'), { sites: [] });
});

test("TVBox text envelopes handle UTF-8 and normalize nested site and source arrays", () => {
  const video = { spider: "./plugin.jar", sites: [{ name: "测试", api: "csp_Test" }] };
  for (const encoding of ["base64", "base64url"]) {
    const payload = Buffer.from(JSON.stringify({ video })).toString(encoding);
    for (const prefix of ["", "data**"]) {
      const doc = feedDocument(prefix + payload);
      assert.deepEqual(doc.sites, video.sites);
      assert.equal(doc.spider, video.spider);
    }
  }
  assert.deepEqual(feedDocument('{"storeHouse":[{"sourceUrl":"./子仓"}]}').urls, [{url:"./子仓"}]);
});

test("nested live lists inherit playlist defaults without replacing explicit top-level lists", () => {
  const video = { sites: [{ name: "同名", type: 0, api: "./dual" }],
    lives: [{ name: "同名", type: 0, url: "./dual" }], logo: "./logo" };
  const read = (extra = {}) => feedDocument(JSON.stringify({ video, epg: "./guide", ...extra }));
  const doc = read();
  assert.deepEqual(doc.sites, video.sites);
  assert.deepEqual(doc.lives, video.lives);
  assert.equal(doc.logo, video.logo);
  assert.equal(doc.epg, "./guide");
  assert.deepEqual(read({ sites: [] }).lives, video.lives);
  assert.deepEqual(read({ video: { lives: video.lives } }).lives, video.lives);
  const top = read({ lives: [], logo: "./top" });
  assert.deepEqual(top.lives, []);
  assert.equal(top.logo, "./top");
  assert.throws(() => read({ video: { sites: "bad", lives: [] } }), /invalid_config/);
  assert.throws(() => read({ video: { sites: [], lives: "bad" } }), /invalid_config/);
});

test("feed-only site defaults keep private fields available to the publication filter", () => {
  const { sites } = feedDocument(JSON.stringify({ sites: [
    { key: "source-1", type: "3", api: "csp_Test", header: { sample: "private" } },
    { name: "XML", api: "https://media.example.invalid/xml/feed" },
    { name: "JSON", api: "https://media.example.invalid/api" },
    { name: "Script", api: "https://media.example.invalid/plugin.js" },
  ] }));
  assert.deepEqual(sites.map(site => site.type), [3, 0, 1, undefined]);
  assert.equal(sites[0].name, "source-1");
  assert.equal(sites[0].header.sample, "private");
});

test("HTML, scripts, unrelated documents and malformed input never mean an empty source", () => {
  for (const invalid of [
    "", "<html>{\"sites\":[]}</html>", "let x={\"sites\":[]}", "{}", '["invalid"]',
    '{"sites":[,]}', '{"sites":[],,"urls":[]}', '{"sites":[ /*', '{"sites":"[]"}',
    '/* note */{sites:[]}', '{"sites":[],"lives":"bad"}', "eyJkYXRhIjoxfQ==",
    '{"sites":[]}// ok\n <script>', '{"sites":[]}/* unclosed',
  ]) {
    assert.throws(() => feedDocument(invalid), /feed_html|invalid_config/);
  }
});
