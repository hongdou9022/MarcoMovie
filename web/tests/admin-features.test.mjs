import assert from "node:assert/strict";
import test from "node:test";
import { adminFeatures } from "../admin/src/admin-features.js";

const all = { clientUpdates: true, recycleBin: true, driveSettings: true, driveQr: true,
  sharedMetadata: true, adminWebOnly: true };
const none = Object.fromEntries(Object.keys(all).map(name => [name, false]));
const go = adminCapabilities => ({ adminApi: "go-v1", adminCapabilities });

test("Worker keeps existing features without a Go capability declaration", () => {
  assert.deepEqual(adminFeatures({ role: "admin" }), all);
  assert.deepEqual(adminFeatures({ role: "vip", adminCapabilities: none }), all);
});

test("legacy Go does not enable routes or semantics without explicit capabilities", () => {
  for (const value of [undefined, null, false, "true", [], {}, Object.create(all)]) {
    assert.deepEqual(adminFeatures(go(value)), none);
  }
});

test("new Go enables only capabilities declared as boolean true", () => {
  assert.deepEqual(adminFeatures(go(all)), all);
  for (const name of Object.keys(all)) {
    for (const invalid of [false, 1, "true", {}, []]) {
      const expected = { ...all, [name]: false };
      if (name === "driveSettings") expected.driveQr = false;
      assert.deepEqual(adminFeatures(go({ ...all, [name]: invalid })), expected);
    }
  }
});

test("manual drive settings and QR support are negotiated separately", () => {
  assert.deepEqual(adminFeatures(go({ driveSettings: true })),
    { ...none, driveSettings: true });
  assert.deepEqual(adminFeatures(go({ driveQr: true })), none);
  assert.deepEqual(adminFeatures(go({ recycleBin: true, sharedMetadata: true })),
    { ...none, recycleBin: true, sharedMetadata: true });
});
