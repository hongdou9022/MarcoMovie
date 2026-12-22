import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { normalizeLive, appendLives } from "../worker/src/live.mjs";

const spec = JSON.parse(await readFile(new URL("../contracts/openapi.json", import.meta.url), "utf8"));
const { schemas } = spec.components;
const media = "/api/v2/me/media-settings";

test("web edits, masked account state, device-only secrets and TVBox have distinct contracts", () => {
  const profile = spec.paths[media];
  assert.deepEqual(profile.patch.security, [{ webCookie: [] }]);
  assert.deepEqual(profile.get.security, [{ webCookie: [] }]);
  assert.ok(profile.patch.parameters.some(p => p.name === "X-CSRF-Token" && p.required));
  assert.ok(profile.patch.responses["409"]);
  for (const service of ["tmdb", "mdblist"]) {
    assert.equal(schemas.MediaSettingsPatch.properties[service].properties.apiKey.writeOnly, true);
    assert.ok(schemas.MediaSettings.properties[service].properties.configured);
    assert.ok(!schemas.MediaSettings.properties[service].properties.apiKey);
  }
  const device = spec.paths[media + "/device"].get;
  assert.deepEqual(device.security, [{ bearer: [] }]);
  assert.ok(device.responses["304"]);
  const projections = schemas.DeviceMediaSettings.oneOf.map(v => v.required.slice().sort());
  assert.deepEqual(projections[0], ["revision", "schemaVersion", "tmdb"]);
  assert.deepEqual(projections[1], ["mdblist", "ratings", "revision", "schemaVersion", "tmdb"]);
  assert.equal(schemas.TVBox.properties.lives.items.$ref, "#/components/schemas/PublishedLive");
  assert.deepEqual(schemas.PublishedLive.required, ["key", "name", "url"]);
  assert.ok(!JSON.stringify([schemas.Settings, schemas.TVBox, schemas.PublishedLive]).includes("apiKey"));
  assert.deepEqual(schemas.CustomLineWrite.oneOf.map(v => v.required), [["site"], ["live"]]);
  assert.ok(spec.paths["/api/v2/admin/custom-lines/{id}"].patch.responses["409"]);
});

test("live feeds resolve relative addresses and isolate duplicates without fabricating VOD", () => {
  const base = "https://media.example.invalid/config/main.json";
  const source = {name: "直播", url: "../news.m3u", type: 0, timeout: 12, key: "remote"};
  const parsed = normalizeLive(source, base);
  assert.deepEqual(parsed, {name:"直播", url:"https://media.example.invalid/news.m3u", timeout:12, type:0});
  for (const url of ["http://user:pass@example.invalid/a", "/path?a=b", "#section", "file:///a"]) {
    assert.throws(() => normalizeLive({...source, url}, base));
  }
  const into = () => ({counts:{raw:0, keep:0, sensitive:0}, kept:[], excluded:[]});
  const result = into();
  const append = (to, lives) => appendLives(to,{lives},base,[],[],() => true);
  append(result,[source,source,{...source, url:"data:text/plain,invalid"}]);
  assert.equal(result.kept.length,1);
  assert.deepEqual(result.kept[0].site,parsed);
  assert.equal(result.counts.sensitive,1);
  assert.throws(() => append(into(), [source, {...source, url:"/other.m3u"}]), /duplicate_key/);
});
