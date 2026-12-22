import { fail } from "./common";
import { norm, normalizeSite } from "./domain.mjs";
import { isFeedUrl } from "./feed-url.mjs";
import { feedRules, publishable } from "./feeds";
import { isLivePayload } from "./live.mjs";
import { checkSiteMetadata, livePayload, sitePayload } from "./subscriptions";

export const maxBackup = 4 * 1024 * 1024;
export type Tag = { id: string; name: string };
type Entry = { id: string; enabled: boolean; ordinal: number; remark: string; tags: string[] };
export type Feed = Entry & ReturnType<typeof feedRules> & { name: string; url: string };
export type Line = Entry & {
  kind: "sites" | "custom_lines" | "subscription_lines";
  feedId: string | null;
  identity: string;
  payload: Record<string, any>;
  priorityOverride: number | null;
  settings: Record<string, unknown> | null;
};
export type Catalog = { tags: Tag[]; feeds: Feed[]; lines: Line[] };
type Row = Record<string, any>;
function valid(test: unknown): asserts test {
  if (!test) fail(400, "invalid_backup");
}
function shape(row: Row, keys: string[]) {
  valid(row && typeof row === "object" && !Array.isArray(row) &&
    Object.keys(row).length === keys.length && keys.every(k => Object.hasOwn(row, k)));
}
function identifier(v: unknown): asserts v is string {
  valid(typeof v === "string" && /^[A-Za-z0-9_.:-]{1,128}$/.test(v));
}
function rank(v: number) {
  valid(Number.isSafeInteger(v) && v >= 0);
}
function unique(keys: string[]) {
  valid(new Set(keys).size === keys.length);
}
function checkEntry(row: Row, tagIds: Set<string>): Entry {
  identifier(row.id);
  rank(row.ordinal);
  valid(typeof row.enabled === "boolean" && typeof row.remark === "string" && row.remark.length <= 400);
  valid(Array.isArray(row.tags) && row.tags.every((key: string) => tagIds.has(key)));
  unique(row.tags);
  return { id: row.id, enabled: row.enabled, ordinal: row.ordinal, remark: row.remark, tags: [...row.tags].sort() };
}

export function checkSize(value: unknown) {
  if (new TextEncoder().encode(JSON.stringify(value)).length > maxBackup)
    fail(413, "backup_too_large");
}

// Revalidate portable data at the same boundary as manual and collected sources.
// Never use a supplied encrypted URL, account binding or owner flag.
export function validateBackup(raw: Row): Catalog {
  shape(raw, ["format","version","exportedAt","tags","feeds","lines"]);
  valid(raw.format === "cloudtv.catalog" && raw.version === 1 &&
    typeof raw.exportedAt === "string" && Number.isFinite(Date.parse(raw.exportedAt)));
  valid(Array.isArray(raw.tags) && Array.isArray(raw.feeds) && Array.isArray(raw.lines));
  const tags: Tag[] = raw.tags.map((row: Row) => {
    shape(row, ["id","name"]);
    identifier(row.id);
    valid(typeof row.name === "string" && row.name.trim() && row.name.length <= 50);
    return { id: row.id, name: row.name.trim() };
  });
  unique(tags.map(t => norm(t.name)));
  const tagIds = new Set(tags.map(t => t.id));
  const entryKeys = ["id","enabled","ordinal","remark","tags"];
  const ruleKeys = Object.keys(feedRules({}));
  const feeds: Feed[] = raw.feeds.map((row: Row) => {
    shape(row, [...entryKeys,"name","url",...ruleKeys]);
    valid(typeof row.name === "string" && row.name.trim() && row.name.length <= 128);
    valid(isFeedUrl(row.url) && ruleKeys.every(key => typeof row[key] === "string"));
    return { ...checkEntry(row, tagIds), name: row.name.trim(), url: row.url, ...feedRules(row) };
  });
  const feedIds = new Set(feeds.map(f => f.id));
  const lines: Line[] = raw.lines.map((row: Row) => {
    shape(row, [...entryKeys,"kind","identity","feedId","payload","settings","priorityOverride"]);
    const {kind, identity, feedId, payload, settings, priorityOverride} = row;
    valid(["sites","custom_lines","subscription_lines"].includes(kind));
    const managed = kind === "subscription_lines";
    valid(managed ? feedIds.has(feedId) : feedId === null);
    valid(typeof identity === "string" && identity.trim() && !identity.includes("\0"));
    if (priorityOverride !== null) rank(priorityOverride);
    if (settings !== null) {
      valid(kind === "sites" && typeof settings === "object" && !Array.isArray(settings));
      checkSiteMetadata(settings);
    }
    valid(payload && typeof payload === "object" && !Array.isArray(payload) && publishable(payload));
    let site;
    if (isLivePayload(payload)) {
      valid(kind !== "sites");
      site = livePayload(payload);
    } else if (managed) {
      site = normalizeSite(payload, "https://invalid.invalid/");
      valid(publishable(site));
    } else {
      site = sitePayload(payload);
    }
    // Legacy rows can keep their upstream key. The public snapshot still
    // derives its own stable key from the destination line ID.
    if (Object.hasOwn(payload, "key")) {
      valid(typeof payload.key === "string" && payload.key.length <= 512);
      Object.assign(site, { key: payload.key });
    }
    valid(Object.keys(payload).every(k => Object.hasOwn(site, k)));
    return { ...checkEntry(row, tagIds), kind, identity, feedId, payload: site, settings, priorityOverride };
  });
  unique([...tags, ...feeds, ...lines].map(r => r.id));
  unique(lines.filter(l => l.feedId).map(l => JSON.stringify([l.feedId, l.identity])));
  valid(lines.filter(l => l.settings?.isDefault).length <= 1);
  return { tags, feeds, lines };
}

type Category = "feeds" | "sites" | "customLines" | "managedLines" | "lives" | "tags";
const stat = () => ({ created: 0, updated: 0, skipped: 0 });
export type Change<T> = T & { fresh: boolean };
function conflict(): never { fail(409, "backup_conflict"); }
function equal(a: object, b: object) {
  const stable = (obj: object) => JSON.stringify(obj, (_key, value) => {
    if (!value || Array.isArray(value) || typeof value !== "object") return value;
    return Object.fromEntries(Object.keys(value).sort().map(k => [k,value[k]]));
  });
  return stable(a) === stable(b);
}
function keyLine(row: Line) {
  if (row.feedId) return JSON.stringify([row.feedId, row.identity]);
  const p = row.payload;
  return JSON.stringify([row.kind, p.url ?? null, p.type ?? null, p.api ?? null, p.jar ?? "", p.ext ?? null]);
}

export function planImport(current: Catalog, incoming: Catalog, mode: "merge" | "update") {
  const counts = { feeds: stat(), sites: stat(), customLines: stat(), managedLines: stat(), lives: stat(), tags: stat() };
  const details: {category: Category; action: "created" | "updated"; name: string; previousName: string | null}[] = [];
  const occupied = new Set([...current.tags, ...current.feeds, ...current.lines].map(r => r.id));
  const ids = new Map<string, string>();
  const taken = new Set<string>();
  function match<T extends Tag | Feed | Line>(existing: T[], key: (r: T) => string, group: (r: T) => Category) {
    const byId = new Map(existing.map(r => [r.id, r]));
    const byKey = new Map<string, T | null>();
    for (const row of existing) {
      const k = key(row);
      byKey.set(k, byKey.has(k) ? null : row);
    }
    const changes: Change<T>[] = [];
    function add(row: T) {
      const category = group(row);
      const byIdentity = byId.get(row.id);
      const candidate = byKey.get(key(row));
      if (!byIdentity && (candidate === null || occupied.has(row.id))) conflict();
      const old = byIdentity ?? candidate;
      const id = old?.id ?? row.id;
      if (taken.has(id) || (old && group(old) !== category)) conflict();
      taken.add(id);
      ids.set(row.id, id);
      const mapped = { ...row, id };
      // Hand-created lines use the local ID as their identity. Never replace it
      // with the source installation's ID when matching by API or playlist.
      if (old && "identity" in old && "identity" in mapped && !mapped.feedId)
        mapped.identity = old.identity;
      if (old && (mode === "merge" || equal(old, mapped))) {
        counts[category].skipped++;
        return old;
      }
      if (old && candidate && candidate.id !== old.id) conflict();
      const action = old ? "updated" : "created";
      counts[category][action]++;
      const nameOf = (entry: T) => "name" in entry ? entry.name : entry.payload.name;
      details.push({category, action, name: nameOf(row), previousName: old ? nameOf(old) : null});
      changes.push({ ...mapped, fresh: !old });
      return mapped;
    }
    return { changes, add };
  }
  const tags = match(current.tags, t => norm(t.name), () => "tags");
  for (const tag of incoming.tags) tags.add(tag);
  const relink = (row: Entry) => row.tags.map(key => ids.get(key)!).sort();
  const feeds = match(current.feeds, f => new URL(f.url).href, () => "feeds");
  const changedSource = new Set<string>();
  for (const feed of incoming.feeds) {
    const result = feeds.add({ ...feed, tags: relink(feed) });
    if (new URL(result.url).href !== new URL(feed.url).href) changedSource.add(feed.id);
  }
  const lines = match(current.lines, keyLine, l =>
    isLivePayload(l.payload) ? "lives" : l.kind === "sites" ? "sites" :
      l.kind === "custom_lines" ? "customLines" : "managedLines");
  const oldLines = new Map(current.lines.map(l => [l.id, l]));
  const defaults = new Set(current.lines.filter(l => l.settings?.isDefault).map(l => l.id));
  for (const line of incoming.lines) {
    const existing = oldLines.get(line.id);
    const feedId = line.feedId ? ids.get(line.feedId)! : null;
    if (existing && (existing.feedId !== feedId || existing.kind !== line.kind ||
        (feedId && existing.identity !== line.identity))) conflict();
    if (line.feedId && changedSource.has(line.feedId)) {
      // A merge must not attach a snapshot to an unrelated, locally edited URL.
      counts[isLivePayload(line.payload) ? "lives" : "managedLines"].skipped++;
      continue;
    }
    const result = lines.add({ ...line, feedId, tags: relink(line) });
    if (result.settings?.isDefault) defaults.add(result.id);
    else defaults.delete(result.id);
  }
  if (defaults.size > 1) conflict();
  return { counts, details, tags: tags.changes, feeds: feeds.changes, lines: lines.changes };
}
