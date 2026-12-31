// Shared by the publisher and Worker. Validate the original text before URL
// normalization. The station only fetches a fixed raw.githubusercontent.com path.
export const MAX_INDEX = 65536;
export const STALE_AFTER = 366 * 86400000;
export const ABIS = {
  "android-mobile": ["arm64-v8a", "armeabi-v7a"],
  "android-tv": ["arm64-v8a", "armeabi-v7a"],
  windows: ["x64"],
  ios: ["arm64"],
};
const KINDS = {
  android_phone: "android-mobile", android_pad: "android-mobile", android_tv: "android-tv",
  windows: "windows", ios_phone: "ios", ios_pad: "ios",
};
function valid(value) {
  if (!value) throw Error("invalid_update_data");
}
function record(o) {
  valid(o && typeof o === "object" && !Array.isArray(o));
}
function exact(o, names) {
  record(o);
  valid(Object.keys(o).length === names.length && names.every(k => Object.hasOwn(o, k)));
}
function integer(v, min = 1, max = Number.MAX_SAFE_INTEGER) {
  valid(Number.isSafeInteger(v) && v >= min && v <= max);
}
function clean(s) {
  valid(typeof s === "string" && s.length <= 512);
  return s.trim();
}
export function normalizeRepository(v) {
  const raw = clean(v);
  valid(/^[\x21-\x7e]+$/.test(raw));
  const parts = /^(?:https:\/\/github\.com\/)?([a-z0-9][a-z0-9-]{0,38})\/([a-z0-9_.-]+)(?:\/releases)?\/?$/i.exec(raw);
  valid(parts && !parts[1].includes("--") && !parts[1].endsWith("-"));
  const name = parts[2].replace(/\.git$/i, "");
  valid(name && name.length <= 100 && !/^(?:\.|\.\.)$|\.git$/i.test(name));
  return parts[1] + "/" + name;
}
export function normalizeProxy(v) {
  const raw = clean(v);
  valid(raw.length <= 240 && /^[\x21-\x7e]+$/.test(raw));
  const parts = /^https:\/\/([a-z0-9.-]+)((?:\/[a-z0-9._~-]+)*)\/?$/i.exec(raw);
  valid(parts);
  const host = parts[1].toLowerCase();
  const labels = host.split(".");
  valid(host.length <= 253 && labels.length > 1 && /^[a-z]{2,63}$/.test(labels.at(-1)));
  valid(labels.every(s => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(s)));
  valid(!/^(localhost|local|lan|internal|home|arpa|onion|test|invalid|example|localdomain|intranet)$/.test(labels.at(-1)));
  valid(host !== "github.com" && host !== "raw.githubusercontent.com");
  valid(!parts[2].split("/").some(p => p === "." || p === ".."));
  const url = "https://" + host + parts[2] + "/";
  valid(url.length <= 240);
  return url;
}
export function updateSettings(body) {
  exact(body, ["revision", "enabled", "provider", "repository", "allowPreview", "intervalHours", "proxies"]);
  integer(body.revision, 0);
  integer(body.intervalHours, 1, 24);
  valid(body.provider === "github" && typeof body.enabled === "boolean" && typeof body.allowPreview === "boolean");
  valid(Array.isArray(body.proxies) && body.proxies.length <= 6);
  const proxies = body.proxies.map(p => {
    exact(p, ["url", "enabled"]);
    valid(typeof p.enabled === "boolean");
    return { url: normalizeProxy(p.url), enabled: p.enabled };
  });
  valid(new Set(proxies.map(p => p.url)).size === proxies.length);
  return { ...body, repository: normalizeRepository(body.repository), proxies };
}
export function releaseTag(r) {
  return "cloudtv-" + r.platform + "-v" + r.versionName;
}
export function artifactUrl(repo, release, abi) {
  const { platform, versionName } = release;
  const root = "https://github.com/" + repo + "/releases/";
  if (platform === "ios") return root + "tag/" + releaseTag(release);
  const ext = platform === "windows" ? ".zip" : ".apk";
  return root + "download/" + releaseTag(release) + "/MarcoMovie-" + versionName + "-" + platform + "-" + abi + ext;
}
export function validateRelease(r, repo) {
  exact(r, ["platform", "channel", "versionName", "build", "minOS", "notes", "artifacts"]);
  const { platform, versionName, artifacts } = r;
  valid(typeof platform === "string" && Object.hasOwn(ABIS, platform));
  valid(r.channel === "stable" || r.channel === "preview");
  valid(typeof versionName === "string" && versionName.length <= 48 &&
    /^[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?$/.test(versionName));
  valid(r.channel !== "stable" || !versionName.includes("-"));
  integer(r.build, 1, 2147483646);
  integer(r.minOS, 1, 999);
  valid(typeof r.notes === "string" && r.notes.length <= 2000 && !/[\uD800-\uDFFF]/u.test(r.notes));
  record(artifacts);
  valid(Object.keys(artifacts).length > 0);
  for (const [abi, asset] of Object.entries(artifacts)) {
    valid(ABIS[platform].includes(abi));
    const url = artifactUrl(repo, r, abi);
    if (platform === "ios") {
      exact(asset, ["url"]);
      valid(typeof asset.url === "string" && asset.url.length <= 512 && (asset.url === url ||
        /^https:\/\/testflight\.apple\.com\/join\/[A-Za-z0-9]+$/.test(asset.url) ||
        /^https:\/\/apps\.apple\.com\/(?:[A-Za-z]{2}\/)?app\/(?:[A-Za-z0-9_-]+\/)?id[0-9]+$/.test(asset.url)));
    } else {
      exact(asset, ["url", "size", "sha256"]);
      integer(asset.size, 1, platform === "windows" ? 2147483647 : 134217728);
      valid(asset.url === url && typeof asset.sha256 === "string" && /^[0-9a-f]{64}$/.test(asset.sha256));
    }
  }
}

function sameFiles(a, b) {
  return a.build === b.build && a.versionName === b.versionName && a.minOS === b.minOS &&
    ABIS[a.platform].every(abi => {
      const x = a.artifacts[abi], y = b.artifacts[abi];
      return x === y || (x && y && x.url === y.url && x.size === y.size && x.sha256 === y.sha256);
    });
}
// Keep high-water marks on withdrawal. A preview may be promoted as-is, but
// neither a tag nor an integer build can be reused to serve new bytes.
export function advanceHistory(history, releases) {
  const next = { ...history };
  const seen = new Set();
  for (const r of releases) {
    const key = r.platform + ":" + r.channel;
    valid(!seen.has(key));
    seen.add(key);
    valid(!history[key] || history[key].build <= r.build);
    for (const old of [...Object.values(history), ...Object.values(next)]) {
      if (old.platform === r.platform && (old.build === r.build || old.versionName === r.versionName)) {
        valid(sameFiles(old, r));
      }
    }
    next[key] = r;
  }
  return next;
}
export function validateIndex(doc, repository, now) {
  exact(doc, ["schema", "repository", "serial", "issuedAt", "expiresAt", "releases"]);
  valid(doc.schema === 1 && normalizeRepository(doc.repository) === doc.repository &&
    doc.repository.toLowerCase() === repository.toLowerCase());
  integer(doc.serial);
  integer(doc.issuedAt);
  integer(doc.expiresAt);
  valid(doc.issuedAt <= now + 300000 && doc.expiresAt > now && doc.expiresAt > doc.issuedAt &&
    doc.expiresAt - doc.issuedAt <= STALE_AFTER);
  valid(Array.isArray(doc.releases) && doc.releases.length <= 8);
  for (const r of doc.releases) validateRelease(r, doc.repository);
  advanceHistory({}, doc.releases);
}

function binary(s) {
  valid(typeof s === "string" && s.length > 0 && s.length <= MAX_INDEX);
  const raw = atob(s);
  valid(btoa(raw) === s);
  return Uint8Array.from(raw, c => c.charCodeAt(0));
}
const scheme = { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" };
export async function verifyIndex(raw, repository, now, spki) {
  valid(typeof raw === "string" && new TextEncoder().encode(raw).length <= MAX_INDEX);
  const envelope = JSON.parse(raw);
  exact(envelope, ["schema", "payload", "signature"]);
  valid(envelope.schema === 1);
  const data = binary(envelope.payload), signature = binary(envelope.signature);
  valid(signature.length === 384);
  const key = await crypto.subtle.importKey("spki", binary(spki), scheme, false, ["verify"]);
  valid(key.algorithm.modulusLength === 3072 && await crypto.subtle.verify(scheme.name, key, signature, data));
  const doc = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(data));
  validateIndex(doc, repository, now);
  return { doc, envelope };
}
export function deviceRequest(kind, query) {
  const platform = KINDS[kind];
  valid(platform && [...query].length === 4);
  const channel = query.get("channel"), abi = query.get("abi");
  valid((channel === "stable" || channel === "preview") && ABIS[platform].includes(abi));
  function number(name, max) {
    const s = query.get(name);
    valid(s && /^[1-9]\d{0,9}$/.test(s));
    integer(Number(s), 1, max);
    return Number(s);
  }
  return { platform, channel, abi, build: number("build", 2147483646), os: number("os", 999) };
}
export function selectRelease(device, settings, releases) {
  if (!settings.enabled) return { state: "disabled" };
  if (!releases) return { state: "unavailable" };
  const preview = settings.allowPreview && device.channel === "preview";
  const all = releases.filter(r => r.platform === device.platform && (r.channel === "stable" || preview));
  if (!all.length) return { state: "empty" };
  const newer = all.filter(r => r.build > device.build);
  if (!newer.length) return { state: "current" };
  const best = newer.filter(r => r.minOS <= device.os && Object.hasOwn(r.artifacts, device.abi))
    .sort((a,b) => b.build - a.build || (a.channel === "stable" ? -1 : 1))[0];
  if (!best) return { state: "incompatible" };
  return { state: "available", release: best };
}
export function matchUpdate(device, settings, signed) {
  const result = selectRelease(device, settings, signed?.doc.releases);
  if (!result.release) return result;
  const best = result.release;
  return {
    state: "available", repository: signed.doc.repository, channel: best.channel,
    proxies: settings.proxies.filter(p => p.enabled).map(p => p.url), manifest: signed.envelope,
  };
}
