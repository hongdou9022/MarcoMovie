// Passwords and the derived key stay in the browser. The API receives the
// same ordinary backup document for both import modes.
const plainLimit = 4 * 1024 * 1024;
const fileLimit = 6 * 1024 * 1024;
const utf8 = new TextEncoder();
const header = Object.freeze({
  format: "cloudtv.encrypted",
  version: 1,
  cipher: "AES-256-GCM",
  kdf: "PBKDF2-SHA256",
  iterations: 600000,
});
const additionalData = utf8.encode(JSON.stringify(header));
const tagBytes = 16;

function invalid() {
  throw Error("invalid_backup");
}

function checkSize(text, limit) {
  if (typeof text !== "string") invalid();
  if (text.length > limit || utf8.encode(text).length > limit)
    throw Error("backup_too_large");
}

function parse(text) {
  let data;
  try {
    data = JSON.parse(text.replace(/^\uFEFF/, ""));
  } catch {
    invalid();
  }
  if (!data || typeof data !== "object" || Array.isArray(data)) invalid();
  return data;
}

function base64(bytes) {
  let raw = "";
  for (let i = 0; i < bytes.length; i += 32768)
    raw += String.fromCharCode(...bytes.subarray(i, i + 32768));
  return btoa(raw);
}

function bytes(text, min, max = min) {
  if (typeof text !== "string" || text.length > Math.ceil(max / 3) * 4) invalid();
  let raw;
  try {
    raw = atob(text);
  } catch {
    invalid();
  }
  if (raw.length < min || raw.length > max || btoa(raw) !== text) invalid();
  const data = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) data[i] = raw.charCodeAt(i);
  return data;
}

function readFile(text) {
  checkSize(text, fileLimit);
  const data = parse(text);
  if (data.format !== header.format) {
    if ("ciphertext" in data || "kdf" in data || "cipher" in data) invalid();
    checkSize(text, plainLimit);
    return { data };
  }
  // Reject unknown versions and any caller-supplied work factor before PBKDF2.
  if (Object.keys(data).length !== Object.keys(header).length + 3 ||
      Object.entries(header).some(([k, v]) => data[k] !== v)) invalid();
  return {
    salt: bytes(data.salt, 16),
    iv: bytes(data.iv, 12),
    ciphertext: bytes(data.ciphertext, tagBytes + 2, plainLimit + tagBytes),
  };
}

async function derive(password, salt, usage) {
  if (typeof password !== "string" || !password) throw Error("backup_password");
  if (!globalThis.crypto?.subtle) invalid();
  const key = await crypto.subtle.importKey("raw", utf8.encode(password), "PBKDF2", false, ["deriveKey"]);
  return crypto.subtle.deriveKey(
    { name: "PBKDF2", hash: "SHA-256", iterations: header.iterations, salt },
    key, { name: "AES-GCM", length: 256 }, false, [usage],
  );
}

export function encryptedBackup(text) {
  return !!readFile(text).ciphertext;
}

export async function encodeBackup(backup, password = "") {
  if (!backup || typeof backup !== "object" || Array.isArray(backup) ||
      backup.format === header.format) invalid();
  let text;
  try {
    text = JSON.stringify(backup);
  } catch {
    invalid();
  }
  checkSize(text, plainLimit);
  if (password === "") return text;
  const salt = crypto.getRandomValues(new Uint8Array(16));
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const key = await derive(password, salt, "encrypt");
  const sealed = await crypto.subtle.encrypt(
    { name: "AES-GCM", iv, additionalData }, key, utf8.encode(text),
  );
  return JSON.stringify({
    ...header, salt: base64(salt), iv: base64(iv), ciphertext: base64(new Uint8Array(sealed)),
  });
}

export async function decodeBackup(text, password = "") {
  const { data, salt, iv, ciphertext } = readFile(text);
  if (data) return data;
  const key = await derive(password, salt, "decrypt");
  let clear;
  try {
    clear = await crypto.subtle.decrypt({ name: "AES-GCM", iv, additionalData }, key, ciphertext);
  } catch {
    throw Error("backup_password");
  }
  let json;
  try {
    json = new TextDecoder("utf-8", { fatal: true }).decode(clear);
  } catch {
    invalid();
  }
  return parse(json);
}
