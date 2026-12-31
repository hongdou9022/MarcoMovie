// Some TVBox feeds are served as plain text, even with a text/html header.
// Only accept data documents. Never run scripts or extract JSON from a web page.
function parseJson(text) {
  try {
    return JSON.parse(text);
  } catch {
    // Strip JSONC comments and trailing commas outside quoted strings only.
    const parts = [];
    let start = 0, comma = -1, last = "";
    for (let i = 0; i < text.length; i++) {
      const ch = text[i];
      if (/\s/.test(ch)) continue;
      if (ch === "/" && (text[i + 1] === "/" || text[i + 1] === "*")) {
        parts.push(text.slice(start, i), " ");
        if (text[i + 1] === "/") {
          while (i + 1 < text.length && !/[\r\n]/.test(text[i + 1])) i++;
        } else {
          i = text.indexOf("*/", i + 2);
          if (i < 0) throw Error("invalid_config");
          i++;
        }
        start = i + 1;
        continue;
      }
      if (ch === '"') {
        while (++i < text.length && text[i] !== '"')
          if (text[i] === "\\") i++;
      } else if (ch === ",") {
        if (last === "[" || last === "{" || last === ",") throw Error("invalid_config");
        last = ",";
        parts.push(text.slice(start, i), ",");
        comma = parts.length - 1;
        start = i + 1;
        continue;
      } else if ((ch === "}" || ch === "]") && comma !== -1) {
        parts[comma] = "";
      }
      comma = -1;
      last = ch;
    }
    parts.push(text.slice(start));
    return JSON.parse(parts.join(""));
  }
}

// Keep the phone importer's name and HTTP type defaults local to feed ingestion.
// The server still checks every original field before publishing any line.
function applySiteDefaults(site) {
  if (!site || typeof site !== "object" || Array.isArray(site)) return;
  if ((site.name == null || site.name === "") && typeof site.key === "string")
    site.name = site.key;
  if (typeof site.type === "string" && /^[0134]$/.test(site.type.trim()))
    site.type = Number(site.type);
  if (site.type == null && !site.jar && typeof site.api === "string" &&
      /^https?:\/\//i.test(site.api) && !/\.(?:m?js|py|jar)(?:[?#]|$)/i.test(site.api))
    site.type = /xml/i.test(new URL(site.api).pathname) ? 0 : 1;
}

export function feedDocument(body) {
  let text = body.trim();
  if (text.startsWith("<")) throw Error("feed_html");
  let data;
  try {
    if (!/^(?:\{|\/[/*])/.test(text)) {
      const marker = text.lastIndexOf("**");
      const encoded = (marker < 0 ? text : text.slice(marker + 2)).replace(/\s/g, "");
      if (!/^[a-zA-Z0-9+/_-]+={0,2}$/.test(encoded)) throw Error();
      const raw = atob(encoded.replace(/-/g, "+").replace(/_/g, "/"));
      text = new TextDecoder("utf-8", { fatal: true }).decode(
        Uint8Array.from(raw, (ch) => ch.charCodeAt(0)),
      ).trim();
    }
    data = parseJson(text);
  } catch {
    throw Error("invalid_config");
  }
  if (!data || typeof data !== "object" || Array.isArray(data))
    throw Error("invalid_config");
  // Each explicit list (including []) wins over the corresponding video list.
  // Keep malformed nested lists visible to validation before reconciling a feed.
  if (data.sites === undefined && data.video?.sites !== undefined) {
    data.sites = data.video.sites;
    if (data.video.spider != null) data.spider = data.video.spider;
  }
  if (data.lives === undefined && data.video?.lives !== undefined) {
    data.lives = data.video.lives;
    for (const key of ["logo", "epg"])
      if (data.video[key] != null) data[key] = data.video[key];
  }
  if (data.urls === undefined && Array.isArray(data.storeHouse))
    data.urls = data.storeHouse.map((entry) => ({ url: entry?.sourceUrl }));
  if ((data.sites !== undefined && !Array.isArray(data.sites)) ||
      (data.lives !== undefined && !Array.isArray(data.lives)) ||
      (!data.sites && !data.lives && !(Array.isArray(data.urls) && data.urls.length)))
    throw Error("invalid_config");
  if (data.sites?.length > 10000) throw Error("feed_limits");
  try {
    data.sites?.forEach(applySiteDefaults);
  } catch {
    throw Error("invalid_config");
  }
  return data;
}
