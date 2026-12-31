import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { normalizeLive, appendLives } from "../worker/src/live.mjs";

const spec = JSON.parse(await readFile(new URL("../contracts/openapi.json", import.meta.url), "utf8"));
const { schemas } = spec.components;
const media = "/api/v2/me/media-settings";
const drives = "/api/v2/me/drive-settings";
const driveKeys = ["quark", "uc", "baidu", "ali", "115", "189", "139", "123", "thunder", "pikpak", "uc_tv"].sort();
const ref = name => "#/components/schemas/" + name;

test("administrator Web sessions and VIP-only device and drive access are explicit", () => {
  assert.match(spec.paths["/api/v2/auth/login"].post.responses[403].description,/vip_required/);
  assert.ok(spec.paths["/api/v2/auth/refresh"].post.responses[401]);
  for (const [path, methods] of Object.entries(spec.paths)) {
    for (const [method,op] of Object.entries(methods)) {
      if (path.startsWith("/api/v2/admin/")) {
        assert.deepEqual(op.security,[{webCookie:[]}]);
        if (method!=="get") assert.ok(op.parameters.some(p=>p.name==="X-CSRF-Token" && p.required));
      }
      if (path.startsWith(drives)) {
        assert.equal(op["x-required-role"],"vip");
        assert.ok(op.responses[403]);
      }
    }
  }
});

test("administrator metadata is inherited by VIP devices, masked on the Web and absent from TVBox", () => {
  const profile = spec.paths[media];
  for (const op of Object.values(profile)) {
    assert.equal(op["x-required-role"],"admin");
    assert.ok(op.responses[403]);
  }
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
  assert.equal(device["x-required-role"],"vip");
  assert.ok(device.responses[403]);
  assert.deepEqual(device.security, [{ bearer: [] }]);
  assert.ok(device.responses["304"]);
  const header=device.parameters.find(p=>p.name==="X-CloudTV-Media");
  assert.equal(header.in,"header");
  assert.equal(header.required,false);
  assert.equal(header.example,"2");
  assert.match(header.description,/android_tv/);
  assert.match(device.responses[200].headers.Vary.description,/X-CloudTV-Media/);
  assert.deepEqual(device.responses[304].headers,device.responses[200].headers);
  assert.equal(spec.paths[drives+"/device"].get.parameters.some(p=>p.name===header.name),false);
  const projections = schemas.DeviceMediaSettings.oneOf.map(v => v.required.slice().sort());
  assert.deepEqual(projections[0], ["revision", "schemaVersion", "tmdb"]);
  assert.deepEqual(projections[1], ["mdblist", "ratings", "revision", "schemaVersion", "tmdb"]);
  assert.equal(schemas.TVBox.properties.lives.items.$ref, "#/components/schemas/PublishedLive");
  assert.deepEqual(schemas.PublishedLive.required, ["key", "name", "url"]);
  assert.ok(!JSON.stringify([schemas.Settings, schemas.TVBox, schemas.PublishedLive]).includes("apiKey"));
  assert.deepEqual(schemas.CustomLineWrite.oneOf.map(v => v.required), [["site"], ["live"]]);
  assert.ok(spec.paths["/api/v2/admin/custom-lines/{id}"].patch.responses["409"]);
});

test("metadata accepts saved or new keys, requires explicit null on clear and always manages ratings", () => {
  for (const service of ["tmdb", "mdblist"]) {
    const edit = schemas.MediaSettingsPatch.properties[service];
    const state = schemas.MediaSettings.properties[service];
    assert.deepEqual(edit.properties.mode.enum, ["enabled", "disabled"]);
    assert.deepEqual(state.properties.mode.enum, ["enabled", "disabled"]);
    assert.deepEqual(edit.required, ["mode"]);
    assert.deepEqual(edit.oneOf, [
      {properties: {mode: {const: "enabled"}, apiKey: {type: "string"}}},
      {properties: {mode: {const: "disabled"}, apiKey: {type: "null"}}, required: ["apiKey"]},
    ]);
    for (const projection of schemas.DeviceMediaSettings.oneOf) {
      if (!projection.properties[service]) continue;
      const [off, on] = projection.properties[service].oneOf;
      assert.deepEqual(off.properties, {mode: {const: "disabled"}});
      assert.equal(off.additionalProperties, false);
      assert.equal(on.properties.mode.const, "enabled");
      assert.ok(on.required.includes("apiKey"));
    }
  }
  for (const model of [schemas.MediaSettings, schemas.MediaSettingsPatch, schemas.DeviceMediaSettings.oneOf[1]])
    assert.equal(model.properties.ratings.$ref, ref("MediaRatings"));
  assert.equal(schemas.MediaRatings.properties.managed.const, true);
  assert.ok(schemas.MediaRatings.required.includes("managed"));
});

test("drive settings restrict status and changes to web sessions and secrets to bound Android and Windows clients", () => {
  const profile = spec.paths[drives], bound = spec.paths[drives + "/device"];
  assert.deepEqual(Object.keys(profile).sort(), ["get", "patch"]);
  assert.deepEqual(Object.keys(bound), ["get"]);
  for (const op of Object.values(profile)) {
    assert.deepEqual(op.security, [{webCookie: []}]);
    assert.equal(op["x-authorization"], "web-only");
    assert.equal(op.responses[200].content["application/json"].schema.$ref, ref("DriveSettings"));
    assert.ok(op.responses[503]);
  }
  assert.ok(profile.patch.parameters.some(p => p.name === "X-CSRF-Token" && p.in === "header" && p.required));
  assert.equal(profile.patch.requestBody.content["application/json"].schema.$ref, ref("DriveSettingsPatch"));
  assert.ok(profile.patch.responses[409]);
  assert.ok(profile.patch.responses[400]);
  const device = bound.get;
  assert.deepEqual(device.security, [{bearer: []}]);
  for (const method of [device, spec.paths[media + "/device"].get, ...Object.values(spec.paths["/api/v2/me/series-schedule"])]) {
    assert.equal(method["x-authorization"], "bound-android-ios-or-windows");
    assert.deepEqual(method.security, [{bearer: []}]);
  }
  assert.equal(device.responses[200].content["application/json"].schema.$ref, ref("DeviceDriveSettings"));
  assert.ok(device.parameters.some(p => p.name === "If-None-Match" && p.in === "header" && !p.required));
  assert.ok(device.responses[200].headers.ETag);
  assert.ok(device.responses[304] && !device.responses[304].content);
  assert.ok(device.responses[503]);
});

test("QR authorization is browser-only, scoped and never returns the credential", () => {
  const models={start:"DriveQrCode",poll:"DriveQrStatus",cancel:"DriveQrCancelled",save:"DriveSettings"};
  for (const [action,model] of Object.entries(models)) {
    const path=spec.paths[drives+"/qr/"+action];
    assert.deepEqual(Object.keys(path),["post"]);
    assert.deepEqual(path.post.security,[{webCookie:[]}]);
    assert.ok(path.post.parameters.some(p=>p.name==="X-CSRF-Token"&&p.in==="header"&&p.required));
    assert.equal(path.post.requestBody.content["application/json"].schema.$ref,
      ref(action==="start"?"DriveQrStart":"DriveQrSession"));
    assert.equal(path.post.responses[200].content["application/json"].schema.$ref,ref(model));
  }
  const [standard,tv]=schemas.DriveQrStart.oneOf;
  assert.deepEqual(standard.properties.drive.enum,["quark","uc","baidu","ali","115","123"]);
  assert.deepEqual(schemas.DriveQrSession.required,["id"]);
  assert.deepEqual(schemas.DriveQrStatus.required,["status"]);
  assert.deepEqual(tv.required,["drive","revision","acceptExchange"]);
  assert.equal(tv.properties.drive.const,"uc_tv");
  assert.equal(tv.properties.acceptExchange.const,true);
  assert.deepEqual(schemas.DriveQrCode.oneOf.map(x=>x.required),[["id","qr","expiresAt"],["id","qrImage","expiresAt"]]);
});

test("drive state is masked, writes are sparse and device snapshots can be empty after a clear", () => {
  const web = schemas.DriveSettings, patch = schemas.DriveSettingsPatch, device = schemas.DeviceDriveSettings;
  for (const [model, fields] of [[web, ["revision", "updatedAt", "drives"]], [patch, ["revision", "drives"]],
      [device, ["schemaVersion", "revision", "drives"]]]) {
    assert.equal(model.additionalProperties, false);
    assert.deepEqual(Object.keys(model.properties).sort(), fields.sort());
    assert.deepEqual([...model.required].sort(), fields);
    assert.equal(model.properties.drives.additionalProperties, false);
    assert.deepEqual(Object.keys(model.properties.drives.properties).sort(), driveKeys);
  }
  assert.deepEqual([...web.properties.drives.required].sort(), driveKeys);
  assert.deepEqual(schemas.DriveStatus.properties, {configured: {type: "boolean"}});
  assert.deepEqual(schemas.DriveStatus.required, ["configured"]);
  assert.equal(schemas.DriveStatus.additionalProperties, false);
  assert.deepEqual(patch.properties.drives.required, []);
  assert.equal(patch.properties.drives.minProperties, 1);
  assert.equal(device.properties.schemaVersion.const, 1);
  assert.deepEqual(device.properties.drives.required, []);
  assert.equal(device.properties.drives.minProperties ?? 0, 0);
  for (const key of driveKeys) {
    assert.equal(web.properties.drives.properties[key].$ref, ref("DriveStatus"));
    const field = patch.properties.drives.properties[key];
    assert.equal(field.writeOnly, true);
    assert.deepEqual(field.oneOf, [{$ref: ref("DriveCredential")}, {type: "null"}]);
    assert.deepEqual(device.properties.drives.properties[key], {$ref: ref("DriveCredential")});
  }
  const credential = schemas.DriveCredential;
  assert.equal(credential.minLength, 10);
  assert.equal(credential.maxLength, 8192);
  const printable = new RegExp(credential.pattern);
  assert.ok(printable.test("sample=fixture; text=123"));
  for (const bad of ["first\nsecond", "first\rsecond", "first\tsecond", "not-ASCII-测试"])
    assert.ok(!printable.test(bad));
  for (const [name, schema] of Object.entries(schemas))
    if (!["DriveSettingsPatch", "DeviceDriveSettings"].includes(name))
      assert.ok(!JSON.stringify(schema).includes(ref("DriveCredential")), name);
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
