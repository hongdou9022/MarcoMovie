import { isFeedUrl } from "./feed-url.mjs";
import { nameFilter, selectLine } from "./domain.mjs";

// Public TVBox playlist addresses only. Keep every live field out of the VOD parser.
// A signed playlist or login header cannot be safely published on a shareable link.
function address(value, base) {
  if (typeof value !== "string" || !value.trim() || value.length > 2048 ||
      /[\x00-\x20\\?#]/.test(value.trim())) throw Error("invalid_live");
  const url = new URL(value.trim(), base);
  if (!isFeedUrl(url.href) || url.search || url.hash || url.href.length > 2048)
    throw Error("invalid_live");
  return url.href;
}

export function normalizeLive(raw, base = undefined) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw) ||
      typeof raw.name !== "string" || !raw.name.trim() || raw.name.length > 128 ||
      /[\x00-\x1f\x7f]/.test(raw.name) || raw.api || raw.jar || raw.groups || raw.channels)
    throw Error("invalid_live");
  const out = { name: raw.name.trim(), url: address(raw.url, base) };
  for (const key of ["epg", "logo", "referer", "origin"]) {
    if (raw[key]) out[key] = address(raw[key], base);
  }
  if (raw.ua) {
    if (typeof raw.ua !== "string" || raw.ua.length > 512 || /[\x00-\x1f\x7f]/.test(raw.ua))
      throw Error("invalid_live");
    out.ua = raw.ua.trim();
  }
  if (Number.isInteger(raw.timeout) && raw.timeout > 0 && raw.timeout <= 30) out.timeout = raw.timeout;
  if (Number.isInteger(raw.type) && raw.type >= 0 && raw.type <= 1) out.type = raw.type;
  return out;
}

// normalizeSite always constructs a fresh { name, type, api, ... } without a top-level url.
// Preserve the existing flags, per-feed ownership and order rather than a parallel catalog.
export function isLivePayload(payload) {
  return typeof payload?.url === "string" && !Object.hasOwn(payload,"api");
}

export function appendLives(result, cfg, base, allow, deny, publishable, include = "") {
  const list = cfg.lives;
  if (list == null) return;
  if (!Array.isArray(list) || list.length > 500) throw Error("invalid_lives");
  const seen = new Map();
  const filter = nameFilter(allow, deny, include);
  for (const [index, item] of list.entries()) {
    result.counts.raw++;
    let site;
    try {
      const source = typeof item === "string" ? { name: "直播 " + (index + 1), url:item } : item;
      if (!publishable(source)) throw Error("sensitive");
      site = normalizeLive({ ...source, epg:source.epg || cfg.epg, logo:source.logo || cfg.logo },base);
      if (!publishable(site)) throw Error("sensitive");
    } catch {
      result.counts.sensitive++;
      result.excluded.push({ name: "[已过滤的直播源]", reason:"sensitive" });
      continue;
    }
    const identity = "live:" + (typeof item?.key === "string" && item.key.trim()
      ? "key:" + item.key.trim() : "url:" + site.url);
    const signature = JSON.stringify(site);
    if (seen.has(identity)) {
      if (seen.get(identity) !== signature) throw Error("duplicate_key");
      continue;
    }
    seen.set(identity, signature);
    selectLine(result, filter, identity, site);
  }
}
