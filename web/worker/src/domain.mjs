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
  return { raw: 0, keep: 0, pinned: 0, blacklist: 0, not_whitelisted: 0, sensitive: 0 };
}
// Call only after address, sensitive-field and duplicate checks.
export function selectLine(result, filter, identity, site) {
  const reason = filter(site.name);
  if (reason === "pinned" || reason === "keep") {
    if (reason === "pinned") result.counts.pinned++;
    result.counts.keep++;
    result.kept.push({ identity, site });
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
export function effective(items, flags) {
  const byId = new Map(items.map((i) => [i.id, i]));
  const value = (i) => (flags.has(i.id) ? flags.get(i.id) : !!i.enabled);
  return items.filter(
    (i) =>
      i.kind !== "feeds" &&
      value(i) &&
      (!i.feedId || (byId.has(i.feedId) && value(byId.get(i.feedId)))),
  );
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
    const key =
      typeof raw.key === "string" && raw.key.trim()
        ? "key:" + raw.key.trim()
        : "anonymous:" +
          JSON.stringify([site.type, site.api, site.ext ?? null]);
    const signature = JSON.stringify(site);
    if (seen.has(key)) {
      if (seen.get(key) !== signature) throw Error("duplicate_key");
      continue;
    }
    seen.set(key, signature);
    selectLine(result, filter, key, site);
  }
  return result;
}
