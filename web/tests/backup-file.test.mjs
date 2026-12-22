import assert from "node:assert/strict";
import test from "node:test";
import { decodeBackup, encodeBackup, encryptedBackup } from "../admin/src/backup-file.js";

const backup = {
  format: "cloudtv.catalog", version: 1,
  feeds: [{ name: "影视 🐼", url: "https://media.example.invalid/备用" }],
  lines: [], tags: [],
};
const password = " 带空格的测试口令 ";

test("plain exports are compact JSON and accept a UTF-8 BOM on import", async () => {
  const text = await encodeBackup(backup);
  assert.equal(text, JSON.stringify(backup));
  assert.equal(encryptedBackup(text), false);
  assert.deepEqual(await decodeBackup("\uFEFF" + text), backup);
  for (const value of ["", "[]", "null", '"x"', "broken"]) {
    await assert.rejects(decodeBackup(value), { message: "invalid_backup" });
  }
  await assert.rejects(encodeBackup(null), { message: "invalid_backup" });
});

test("encrypted exports round-trip with fresh parameters and generic authentication errors", async () => {
  const text = await encodeBackup(backup, password);
  const first = JSON.parse(text);
  const second = JSON.parse(await encodeBackup(backup, password));
  assert.ok(encryptedBackup(text));
  assert.equal(first.format, "cloudtv.encrypted");
  for (const name of ["salt", "iv", "ciphertext"]) assert.notEqual(first[name], second[name]);
  for (const secret of [password, backup.feeds[0].url, backup.feeds[0].name]) {
    assert.ok(!text.includes(secret));
  }
  assert.deepEqual(await decodeBackup(text, password), backup);
  await assert.rejects(decodeBackup(text), { message: "backup_password" });
  await assert.rejects(decodeBackup(text, password.trim()), { message: "backup_password" });
  const damaged = Buffer.from(first.ciphertext, "base64");
  damaged[0] ^= 1;
  await assert.rejects(decodeBackup(JSON.stringify({ ...first, ciphertext: damaged.toString("base64") }),
    password), { message: "backup_password" });
});

test("unsupported envelopes and malformed encoded fields fail before prompting for a password", async () => {
  const record = JSON.parse(await encodeBackup(backup, password));
  for (const patch of [
    { version: 2 }, { format: "cloudtv.catalog" }, { iterations: 1 }, { iterations: 1e12 },
    { kdf: "unknown" }, { cipher: "unknown" }, { salt: "" }, { iv: record.salt },
    { ciphertext: record.iv }, { ciphertext: "%%%" }, { unexpected: true },
  ]) {
    const bad = JSON.stringify({ ...record, ...patch });
    assert.throws(() => encryptedBackup(bad), { message: "invalid_backup" });
    await assert.rejects(decodeBackup(bad), { message: "invalid_backup" });
  }
});

test("UTF-8 byte limits apply before export and during import, including maximum encrypted payloads", async () => {
  const bytes = 4 * 1024 * 1024;
  const value = { ...backup, comment: "" };
  value.comment = "x".repeat(bytes - Buffer.byteLength(JSON.stringify(value)));
  const text = await encodeBackup(value, password);
  assert.ok(Buffer.byteLength(text) < 6 * 1024 * 1024);
  assert.equal((await decodeBackup(text, password)).comment.length, value.comment.length);
  value.comment = "测" + value.comment.slice(1);
  await assert.rejects(encodeBackup(value), { message: "backup_too_large" });
  await assert.rejects(decodeBackup(JSON.stringify(value)), { message: "backup_too_large" });
  assert.throws(() => encryptedBackup("x".repeat(6 * 1024 * 1024 + 1)), { message: "backup_too_large" });
});
