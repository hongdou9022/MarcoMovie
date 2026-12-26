import { pinNames } from "../../shared/feed-names.mjs";

export const categories = [
  "feeds",
  "subscription_lines",
  "custom_lines",
  "sites",
];
export const kinds = [
  "android_phone",
  "android_pad",
  "android_tv",
  "windows",
  "ios_phone",
  "ios_pad",
];
export const norm = (s) => String(s).normalize("NFKC").trim().toLowerCase();
export function terms(v) {
  return [
    ...new Set(
      (Array.isArray(v) ? v.join(",") : String(v ?? ""))
        .split(/[,，、\r\n]+/)
        .map(norm)
        .filter(Boolean),
    ),
  ];
}
export function nameFilter(allow, deny, include = "") {
  const allowed = terms(allow), blocked = terms(deny), pinned = new Set(pinNames(include).map(norm));
  return (name) => {
    if (typeof name !== "string" || !norm(name)) return "invalid";
    const n = norm(name);
    if (pinned.has(n)) return "pinned";
    if (blocked.some((k) => n.includes(k))) return "blacklist";
    return !allowed.length || allowed.some((k) => n.includes(k)) ? "keep" : "not_whitelisted";
  };
}
export function verdict(name, allow, deny) {
  return nameFilter(allow, deny)(name);
}
export function emptyCounts() {
  return { raw: 0, keep: 0, pinned: 0, blacklist: 0, not_whitelisted: 0, sensitive: 0, duplicate: 0 };
}
// Normalized VOD payloads have an api and never a top-level url.
export function isLivePayload(payload) {
  return typeof payload?.url === "string" && !Object.hasOwn(payload, "api");
}
// Compare JSON values structurally. An ext object may contain meaningful nested
// "name" and "key" fields, and arrays may be ordered playback candidates.
function canonical(value) {
  return JSON.stringify(value, (_, v) =>
    v && typeof v === "object" && !Array.isArray(v)
      ? Object.fromEntries(Object.keys(v).sort().map((k) => [k, v[k]]))
      : v);
}
function endpoint(value) {
  if (typeof value !== "string") return value;
  const v = value.trim();
  if (/^https?:\/\//i.test(v)) {
    try { return new URL(v).href; } catch { /* Preserve opaque plugin parameters. */ }
  }
  return v;
}
function playbackKey(site) {
  if (isLivePayload(site))
    return canonical(["live", endpoint(site.url), site.type ?? 0, site.ua ?? "",
      endpoint(site.referer ?? ""), endpoint(site.origin ?? "")]);
  const api = endpoint(site.api);
  // A feed-level spider is copied onto ordinary CMS/T4 entries on import, but
  // only a plugin actually uses it. The ext may supply headers even for CMS.
  const direct = [0, 1, 4].includes(site.type) && /^https?:\/\//i.test(api) &&
    !/\.(?:m?js|py|jar)(?:[?#]|$)/i.test(api);
  let jar = direct ? null : endpoint(site.jar || null);
  if (typeof jar === "string")
    jar = jar.replace(/;md5;[a-f0-9]{32}$/i, (checksum) => checksum.toLowerCase());
  return canonical(["vod", site.type, api, site.ext === "" ? null : site.ext, jar, site.playerType]);
}
// Call only after URL and sensitive-field checks. A rejected alias must not
// consume a slot before an allowed (or explicitly included) alias is seen.
export function selectLine(result, filter, key, site, seenKeys, seenPlayback) {
  const prefix = isLivePayload(site) ? "live:" : "";
  const explicit = typeof key === "string" ? key.trim() : "";
  const identity = explicit ? prefix + "key:" + explicit
    : prefix ? "live:url:" + site.url
    : "anonymous:" + JSON.stringify([site.type, site.api, site.ext ?? null]);
  const line = { identity, site };
  const previous = seenKeys.get(identity);
  if (explicit) {
    // Reject conflicting definitions even if a filter would hide one of them.
    if (previous && playbackKey(previous.site) !== playbackKey(site))
      throw Error("duplicate_key");
    seenKeys.set(identity, line);
  }
  const reason = filter(site.name);
  if (reason === "pinned" || reason === "keep") {
    const signature = playbackKey(site);
    if (seenPlayback.has(signature)) {
      result.counts.duplicate = (result.counts.duplicate ?? 0) + 1;
      result.excluded.push({ name: site.name, reason: "duplicate" });
      return;
    }
    seenPlayback.add(signature);
    if (!explicit) {
      // Keep the existing unambiguous identity. If multiple anonymous variants
      // would collide, key *all* of them by config so reordering cannot swap IDs.
      if (previous) {
        if (previous.identity === identity)
          previous.identity = prefix + "config:" + playbackKey(previous.site);
        line.identity = prefix + "config:" + signature;
      } else seenKeys.set(identity, line);
    }
    if (reason === "pinned") result.counts.pinned++;
    result.counts.keep++;
    result.kept.push(line);
  } else {
    result.counts[reason]++;
    result.excluded.push({ name: site.name, reason });
  }
}
export function scopeItems(items, s) {
  if (
    !["global", "category", "item"].includes(s.scope) ||
    typeof s.follow !== "boolean"
  )
    throw Error("invalid");
  if (s.scope !== "global" && !categories.includes(s.category))
    throw Error("invalid");
  let xs = items.filter(
    (i) =>
      s.scope === "global" ||
      (i.kind === s.category && (s.scope === "category" || s.itemId === i.id)),
  );
  if (s.scope === "item" && xs.length !== 1) throw Error("not_found");
  return xs;
}
function* selectedLines(items, flags) {
  const byId = new Map(items.map((i) => [i.id, i]));
  const value = (i) => (flags.has(i.id) ? flags.get(i.id) : !!i.enabled);
  const enabled = items.filter(
    (i) =>
      i.kind !== "feeds" &&
      value(i) &&
      (!i.feedId || (byId.has(i.feedId) && value(byId.get(i.feedId)))),
  );
  // Choose the winner only after applying this subscriber's parent and line
  // switches. Keep the original catalog (including fallbacks) intact.
  enabled.sort((a, b) =>
    (byId.get(a.feedId)?.ordinal ?? 0) - (byId.get(b.feedId)?.ordinal ?? 0) ||
    (a.ordinal ?? 0) - (b.ordinal ?? 0) || a.id.localeCompare(b.id));
  const seen = new Set();
  for (const item of enabled) {
    const payload = typeof item.payload === "string" ? JSON.parse(item.payload) : item.payload;
    if (payload) {
      const signature = playbackKey(payload);
      if (seen.has(signature)) continue;
      seen.add(signature);
    }
    yield { item, payload };
  }
}
export function effective(items, flags) {
  return Array.from(selectedLines(items, flags), ({ item }) => item);
}
export function subscriptionBody(items, flags) {
  const sites = [], lives = [];
  // A fallback may replace a disabled source without changing the video IDs.
  // Only the server can assert equivalence. Never emit disabled payloads or
  // infer equivalence from names, old aliases or a common parent feed.
  const groups = new Map();
  for (const row of items) {
    if (row.kind === "feeds" || !row.payload) continue;
    const config = typeof row.payload === "string" ? JSON.parse(row.payload) : row.payload;
    if (isLivePayload(config)) continue;
    const signature = playbackKey(config);
    if (!groups.has(signature)) groups.set(signature, []);
    groups.get(signature).push("ct_" + row.id);
  }
  for (const { item, payload } of selectedLines(items, flags)) {
    const entry = { ...payload, key: "ct_" + item.id };
    delete entry.ctAlternates;
    const keys = !isLivePayload(entry) && groups.get(playbackKey(entry));
    if (keys && keys.length > 1)
      entry.ctAlternates = keys.filter(key => key !== entry.key).sort();
    (isLivePayload(entry) ? lives : sites).push(entry);
  }
  return JSON.stringify({ sites, lives, parses: [] });
}
export function summary(items, flags, defaults = {}) {
  const per = (kind) => {
    const list = kind ? items.filter((i) => i.kind === kind) : items;
    const following = list.filter((i) => !flags.has(i.id)).length,
      total = list.length;
    const mode = total
      ? following === 0
        ? "independent"
        : following === total
          ? "following"
          : "partial"
      : kind
        ? defaults[kind] === false
          ? "independent"
          : "following"
        : categories.every((k) => defaults[k] !== false)
          ? "following"
          : categories.every((k) => defaults[k] === false)
            ? "independent"
            : "partial";
    return {
      following,
      total,
      mode,
      ...(kind ? { newItemsFollow: defaults[kind] !== false } : {}),
    };
  };
  return {
    global: per(null),
    categories: Object.fromEntries(categories.map((k) => [k, per(k)])),
  };
}
export function businessDay(ms) {
  return new Date(ms + 8 * 3600000).toISOString().slice(0, 10);
}
export function isOriginAllowed(raw, allowed) {
  let u;
  try {
    u = new URL(raw);
  } catch {
    return false;
  }
  return (
    u.protocol === "https:" &&
    (!u.port || u.port === "443") &&
    !u.username &&
    !u.password &&
    !u.hash &&
    !/^[\d.]+$|:|^localhost(?:\.|$)|\.local$/.test(u.hostname) &&
    allowed.includes(u.hostname)
  );
}
export function normalizeSite(site, base, globalJar = "") {
  if (
    !site ||
    typeof site !== "object" ||
    typeof site.name !== "string" ||
    !norm(site.name) ||
    !Number.isSafeInteger(site.type) ||
    typeof site.api !== "string" ||
    !site.api.trim()
  )
    throw Error("invalid_site");
  const out = { name: site.name.trim(), type: site.type, api: site.api };
  for (const key of [
    "ext",
    "jar",
    "searchable",
    "quickSearch",
    "filterable",
    "playerType",
    "timeout",
  ])
    if (site[key] !== undefined) out[key] = site[key];
  for (const k of ["api", "ext", "jar"])
    if (typeof out[k] === "string" && /^(?:\.\.?\/|\/)/.test(out[k]))
      out[k] = new URL(out[k], base).href;
  if (!out.jar && globalJar)
    out.jar = /^(?:\.\.?\/|\/)/.test(globalJar)
      ? new URL(globalJar, base).href
      : globalJar;
  return out;
}
export function planRefresh(
  cfg,
  base,
  allow,
  deny,
  canPublish = (_value) => true,
  include = "",
  seenPlayback = new Set(),
) {
  if (!cfg || !Array.isArray(cfg.sites)) throw Error("invalid_config");
  if (cfg.sites.length > 10000) throw Error("too_many_sites");
  const kept = [],
    excluded = [],
    seen = new Map();
  const counts = { ...emptyCounts(), raw: cfg.sites.length };
  const result = { kept, excluded, counts };
  const filter = nameFilter(allow, deny, include);
  for (const raw of cfg.sites) {
    if (raw && typeof raw === "object" && !canPublish(raw)) {
      counts.sensitive++;
      excluded.push({ name: "[受保护的来源]", reason: "sensitive" });
      continue;
    }
    const site = normalizeSite(raw, base, cfg.spider);
    if (!canPublish(site)) {
      counts.sensitive++;
      excluded.push({ name: "[受保护的来源]", reason: "sensitive" });
      continue;
    }
    selectLine(result, filter, raw.key, site, seen, seenPlayback);
  }
  return result;
}
