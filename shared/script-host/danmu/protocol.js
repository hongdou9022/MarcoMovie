// SPDX-License-Identifier: GPL-3.0-only
// Companion to the pinned OmniDanmakuEngine. One fresh VM per operation.
// Native hosts own I/O, deadlines, byte budgets and cancellation. Never run
// source scripts, read files or use application cookies in this context.
(() => {
  "use strict";
  const first = new Set(["tencent", "iqiyi", "youku", "bilibili", "imgo", "360", "360kan"]);
  const extra = new Set(["migu", "sohu", "leshi", "hanjutv", "renren", "aiyifan", "douban"]);
  const core = new Set(["api.so.360kan.com", "api.web.360kan.com", "pbaccess.video.qq.com",
    "v.qq.com", "vv.video.qq.com", "dm.video.qq.com", "www.iqiyi.com", "pcw-api.iq.com",
    "pcw-api.iqiyi.com", "mesh.if.iqiyi.com", "cmts.iqiyi.com", "www.bilibili.com",
    "api.bilibili.com", "app.bilibili.com", "www.youku.com", "openapi.youku.com",
    "search.youku.com", "v.youku.com", "acs.youku.com"]);
  const titles = new Map([
    ["m.douban.com/rexxar/api/v2/search", "GET"], ["m.so.tv.sohu.com/search/pc/keyword", "GET"],
    ["so.le.com/s", "GET"], ["jadeite.migu.cn/search/v3/open-search", "POST"],
    ["api.pleasfun.com/search/comprehensive/precise-mixed", "GET"], ["hxqapi.hiyun.tv/api/search/s5", "GET"],
    ["api.xiawen.tv/api/v1/aggregate/search", "GET"], ["rankv21.tripdata.app/v3/list/briefsearch", "GET"],
    ["api.tripdata.app/api/List/GetTitleGetData", "POST"]
  ]);
  const extras = new Map([
    ["jadeite.migu.cn", ["appid", "terminalid"]], ["webapi.miguvideo.com", ["appcode"]],
    ["api.pleasfun.com", ["aliid", "ct", "cv"]],
    ["api.rrmj.plus", ["clientversion","deviceid","clienttype","t","aliid","umid","cv","ct","uet","x-ca-sign"]],
    ["hxqapi.hiyun.tv", ["app","ch","said","uk","vn","sign","vc"]],
    ["api.xiawen.tv", ["version","version-name","channel","app-type","said","di","uid","rp"]],
    ["api.tripdata.app", ["bundleid","appversion","system","systemversion","deviceinfo","deviceid","version",
      "lang","x-timestamp","x-pub","x-sign"]]
  ]);
  const searchPaths = new Set(["mobileso.bz.mgtv.com/aphone/search/rebirth/v2", "pcweb.api.mgtv.com/variety/showlist",
    "pl.hd.sohu.com/videolist", "d-api-m.le.com/detail/episode", "api.rrmj.plus/m-station/drama/page",
    "hxqapi.hiyun.tv/api/common/configs", "hxqapi.hiyun.tv/api/series/detail",
    "hxqapi.hiyun.tv/api/series2/episodes", "hxqapi.hiyun.tv/api/series/programs_v2",
    "api.xiawen.tv/api/v1/series/detail/query"]);
  const commentPaths = new Set(["galaxy.bz.mgtv.com/rdbarrage", "api.danmu.tv.sohu.com/dmh5/dmListAll",
    "hd-my.le.com/danmu/list", "hxqapi.hiyun.tv/api/danmu/playItem/list",
    "api.xiawen.tv/api/v1/bulletchat/episode/get", "api.tripdata.app/api/Video/GetBarrages"]);
  function address(url) {
    if (typeof url !== "string" || url.length > 16384 || /[\x00-\x20\\#\x7f]/.test(url)) return null;
    const m = /^https:\/\/([a-z0-9.-]+)(\/[^?]*)(?:\?.*)?$/.exec(url);
    if (!m || /(?:^|\/)(?:\.|%2e){1,2}(?:\/|$)|%2f|%5c/i.test(m[2])) return null;
    return {host: m[1], path: m[2], key: m[1] + m[2]};
  }
  function allowed(a, method, search) {
    if (!a || (method !== "GET" && method !== "POST")) return false;
    if (core.has(a.host)) return true;
    if (titles.has(a.key)) return search && method === titles.get(a.key);
    if (method === "POST") return search && a.key === "api.tripdata.app/api/Video/VideoChooseGather";
    if (a.key === "api.tripdata.app/api/home/config") return true;
    if (search) return searchPaths.has(a.key) ||
      /^m\.douban\.com\/rexxar\/api\/v2\/(?:movie|tv)\/[1-9]\d{0,17}$/.test(a.key) ||
      /^v3-sc\.miguvideo\.com\/program\/v4\/cont\/content-info\/[1-9]\d{0,17}\/1$/.test(a.key);
    return commentPaths.has(a.key) ||
      /^webapi\.miguvideo\.com\/gateway\/live_barrage\/videox\/barrage\/v2\/list\/[1-9]\d{0,17}\/[1-9]\d{0,17}\/\d{1,5}\/\d{1,5}\/020$/.test(a.key) ||
      /^static-dm\.qwdjapp\.com\/v1\/produce\/danmu\/EPISODE\/[1-9]\d{0,17}$/.test(a.key);
  }
  function requestInfo(id, url, options, search) {
    const a = address(url), method = String(options.method || "GET").toUpperCase();
    if (!allowed(a, method, search)) return null;
    const headers = Object.create(null), body = method === "POST" ? String(options.body || "") : "";
    if (body.length > 524288) return null;
    for (const [key, raw] of Object.entries(options.headers || {})) {
      const name = key.toLowerCase(), value = String(raw);
      if (value.length > 4096 || /[\r\n\0]/.test(value)) continue;
      if (["content-type", "user-agent", "referer", "origin", "accept"].includes(name) ||
          (extras.get(a.host) || []).includes(name) ||
          (name === "cookie" && a.host === "acs.youku.com" &&
            /^_m_h5_tk=[A-Za-z0-9_.%-]+;_m_h5_tk_enc=[A-Za-z0-9_.%-]+;$/.test(value))) {
        headers[name] = value;
      }
    }
    if (method === "POST" && !headers["content-type"]) headers["content-type"] = "application/json";
    const timeout = Math.max(1, Math.min(search ? 3000 : 8000, Number(options.timeoutMs) || 8000));
    return {id, url, method, body, headers, timeout, binary: options.responseType === "base64",
      cool: titles.has(a.key) ? a.host : a.key === "api.bilibili.com/x/v2/dm/web/seg.so" ? "bili-segment" : ""};
  }

  // A catalog URL identifies an episode. It is never passed straight to the transport.
  function page(raw) {
    if (typeof raw !== "string" || raw.length > 4096 || raw.includes("/combine?")) return "";
    const url = raw.replace(/^http:\/\/(v\.qq\.com|v\.youku\.com|www\.iqiyi\.com|www\.bilibili\.com)\//, (_,host) => "https://" + host + "/");
    const a = address(url);
    if (!a) return "";
    if (a.host === "v.youku.com") {
      const direct = /^\/v_show\/id_([a-z0-9_%=-]+)\.html$/i.exec(a.path);
      const query = url.slice(url.indexOf("?")+1).split("&").filter(x => x.startsWith("vid="));
      const value = direct ? direct[1] : a.path === "/video" && query.length === 1 ? query[0].slice(4) : "";
      const video = value.replace(/%3d/ig, "=");
      return /^[\w-]{1,128}={0,2}$/.test(video) ? "https://" + a.host + "/v_show/id_" + video + ".html" : "";
    }
    if (a.host === "v.qq.com") return tencentId(url) ? url : "";
    if (["www.iqiyi.com", "www.bilibili.com"].includes(a.host)) return url;
    const key = url.slice(8);
    if (/^www\.mgtv\.com\/b\/[1-9]\d{0,17}\/[1-9]\d{0,17}\.html$/.test(key) ||
        /^webapi\.miguvideo\.com\/gateway\/live_barrage\/videox\/barrage\/v2\/list\/[1-9]\d{0,17}\/[1-9]\d{0,17}$/.test(key) ||
        /^tv\.sohu\.com\/item\/[1-9]\d{0,17}\.html\?vid=[1-9]\d{0,17}$/.test(key) ||
        /^www\.le\.com\/ptv\/vplay\/[1-9]\d{0,17}\.html$/.test(key) ||
        /^static-dm\.qwdjapp\.com\/v1\/produce\/danmu\/EPISODE\/[1-9]\d{0,17}$/.test(key) ||
        /^hxqapi\.hiyun\.tv\/api\/danmu\/playItem\/list\?(?:pid=[\w-]{1,92}(?:&eid=[\w-]{1,92})?|eid=[\w-]{1,92})$/.test(key) ||
        /^www\.yfsp\.tv\/play\/[\w-]{1,80}\?id=[\w-]{1,80}&videoId=[1-9]\d{0,17}&videoType=\d{1,3}$/.test(key)) return url;
    return "";
  }
  function tencentId(url) {
    const id = /[?&]vid=([a-zA-Z0-9]{11})(?:&|$)/.exec(url) ||
      /\/x\/(?:cover\/[\w-]+|page)\/([a-zA-Z0-9]{11})\.html(?:\?|$)/.exec(url);
    return id ? id[1] : "";
  }

  function text(v) {
    const raw = String(v == null ? "" : v);
    return (raw.normalize ? raw.normalize("NFKC") : raw).trim()
      .replace(/^【(?:qq|iqiyi|youku|tencent|bilibili\d*|imgo|360|sohu|leshi|migu|aiyifan|renren|hanjutv|douban)】\s*/i, "");
  }
  function numeral(s) {
    if (/^\d+$/.test(s)) return +s;
    const digits = "零一二三四五六七八九";
    let total = 0, cur = 0;
    for (const c of s.replace(/两/g,"二").replace(/〇/g,"零")) {
      const n = digits.indexOf(c);
      if (n >= 0) cur = cur * 10 + n;
      else if (c === "十" || c === "百") { total += (cur || 1) * (c === "百" ? 100 : 10); cur = 0; }
      else return 0;
    }
    return total + cur;
  }
  function showInfo(value, date) {
    let name = text(value).replace(/【[^】]{0,48}】\s*from\s+[\w.&+ -]+$/i, "").trim();
    const year = /^(19\d\d|20\d\d)(?=$|[-./年])/.exec(String(date || ""));
    const tag = /[(\[【]\s*((?:19|20)\d\d|n\/a|0)?\s*[)\]】]$/i.exec(name);
    if (tag) name = name.slice(0,tag.index).trim();
    name = name.replace(/[\[(【](?:4k|1080p|2160p|蓝光|高清|超清|完结|全\d+集|更新至第?\d+集)[\])】]$/i,"").trim();
    const season = /(?:第\s*([零一二三四五六七八九十两百\d]+)\s*季|(?:season|s)\s*(\d{1,3}))$/i.exec(name);
    if (season) name = name.slice(0,season.index);
    return {year: Number((year && year[1]) || (tag && tag[1])) || 0,
      name: name.toLowerCase().replace(/[\s\-_:·《》.,，。!！?？()【】]/g, ""),
      season: season ? numeral(season[1] || season[2]) : 0};
  }
  function identity(value) {
    const s = text(value).replace(/^第0+集\s+(?=第.+期)/,"").replace(/[._-](mp4|mkv|flv|avi|ts)$/i,"");
    const edition = (s.match(/沉浸版|加更版?|会员版|纯享版?|先导片?|抢先看|花絮|番外|预告片?|幕后|精编版?|彩蛋|特辑|特别篇|特别版|回顾|衍生|下期看点|未播版?/g) || []).sort().join("/");
    const date = /(?:^|\D)((?:19|20)\d\d)[-./年 ]?(\d\d?)[-./月 ]?(\d\d?)日?(?!\d)/.exec(s);
    const short = !date && /^(\d{2})(\d{2})(?=\s*第[一二三四五六七八九十百\d]+期)/.exec(s);
    const yy = !date && /^(\d\d)([01]\d)([0-3]\d)(?!\d)/.exec(s);
    const y = date ? +date[1] : yy ? 2000 + +yy[1] : 0;
    const mo = date ? +date[2] : yy ? +yy[2] : short ? +short[1] : 0;
    const day = date ? +date[3] : yy ? +yy[3] : short ? +short[2] : 0;
    const issue = /(?:第\s*)?([零〇一二三四五六七八九十百两\d]{1,5})\s*期/.exec(s.replace(/(?:^|\D)\d{6,8}期/," "));
    const episode = /(?:第\s*)?([零〇一二三四五六七八九十百两\d]{1,5})\s*[集话話]|(?:episode|ep|e|#)\s*(\d{1,5})(?!\d)/i.exec(s);
    const numeric = !date && !short && !yy && /^(\d{1,5})(?=$|[\s.:、(上中下])/.exec(s);
    const part = /(?:\d|期|集|话|話)\s*[(\[【]?\s*([上中下])(?:半场|半|集|期|部|篇)?(?=$|[\s:、,。)\]】])/.exec(s);
    const season = /(?:第([一二三四五六七八九十\d]+)季|s(\d{1,3})(?=e\d))/i.exec(s);
    return {day: mo * 100 + day, year:y, edition, part: part ? part[1] : "",
      season: season ? numeral(season[1] || season[2]) : 0,
      issue: issue ? numeral(issue[1]) : 0,
      serial: episode ? numeral(episode[1] || episode[2]) : numeric ? +numeric[1] : 0,
      invalid: !!((date || yy || short) && (mo < 1 || mo > 12 || day < 1 || day > new Date(Date.UTC(y || 2000,mo,0)).getUTCDate()))};
  }
  function match(want, row, season) {
    const id = identity(row);
    if (id.invalid || want.invalid || id.edition !== want.edition || id.part !== want.part ||
        (id.season && id.season !== season) || (want.season && want.season !== season)) return false;
    if (want.day || id.day || want.issue || id.issue) {
      if (want.serial || (!want.day && !want.issue) || id.serial && !id.issue) return false;
      if (want.day && id.day && (want.day !== id.day || want.year && id.year && want.year !== id.year)) return false;
      if (want.issue && id.issue && want.issue !== id.issue) return false;
      return !!((want.day && id.day) || (want.issue && id.issue));
    }
    return want.serial > 0 && want.serial === id.serial;
  }
  function identify(shows, q) {
    const wanted = showInfo(q.title, q.year);
    const label = text(q.episode);
    const episode = identity(label.startsWith(q.title) ? label.slice(q.title.length) : label);
    const season = Number(q.season) || wanted.season || episode.season || 1;
    if (!wanted.name || q.generated || (wanted.season && wanted.season !== season)) return;
    const pool = new Map();
    for (const show of shows) {
      delete show.auto;
      const v = showInfo(show.title,show.year);
      if (v.name !== wanted.name || (v.season || 1) !== season ||
          (v.year && wanted.year && v.year !== wanted.year)) continue;
      if (!pool.has(show.source)) pool.set(show.source, []);
      pool.get(show.source).push(show);
    }
    for (const group of pool.values()) {
      let choices = group;
      const dated = group.filter(s => wanted.year && showInfo(s.title,s.year).year === wanted.year);
      if (dated.length) choices = dated;
      if (choices.length !== 1) continue;
      const show = choices[0];
      const prefix = text(show.title).replace(/【[^】]*】\s*from\s+[\w.&+ -]+$/i,"")
        .replace(/[(\[【]\s*(?:19\d\d|20\d\d|n\/a|0)?\s*[)\]】]$/i,"").trim();
      function labelOf(e) {
        const value = text(e.title);
        if (!prefix || !value.startsWith(prefix)) return value;
        const rest = value.slice(prefix.length);
        if (/^[\s._:·—-]+/.test(rest) || /^(?:第|ep?\d|s\d+e)/i.test(rest))
          return rest.replace(/^[\s._:·—-]+/,"");
        return value;
      }
      const matches = show.episodes.filter(e => {
        if (!q.movie || show.episodes.length !== 1) return match(episode,labelOf(e),season);
        const film = identity(labelOf(e));
        return !film.edition && !film.day && !film.issue && !film.part && film.serial <= 1 &&
          !episode.edition && !episode.day && !episode.issue && !episode.part && episode.serial <= 1;
      });
      if (matches.length !== 1) continue;
      const row = matches[0];
      if (show.episodes.some(o => o.url === row.url && o.title !== row.title)) continue;
      show.auto = show.episodes.indexOf(row);
    }
  }
  function catalogue(raw,q) {
    const shows = [], visited = new Set();
    let weight = 0;
    for (const row of (raw.animes || []).slice(0,64)) {
      if (!row || !(first.has(row.source) || extra.has(row.source)) || !Array.isArray(row.__episodes)) continue;
      const title = text(row.animeTitle).slice(0,240);
      if (!title || row.__episodes.length > 2000) continue;
      const year = showInfo(title,row.startDate || row.year).year;
      const episodes = [], keys = new Set();
      for (const ep of row.__episodes) {
        if (!ep) continue;
        const url = page(ep.url);
        if (!url) continue;
        const name = text(ep.episodeTitle).slice(0,260);
        const key = url + "\n" + name;
        if (keys.has(key)) continue;
        keys.add(key);
        const v = {url, title:name || "未标集号"};
        if (/^[1-9]\d{0,17}$/.test(ep.ctTvId)) v.tvId = String(ep.ctTvId);
        episodes.push(v);
      }
      if (!episodes.length) continue;
      const key = row.source + "\n" + title + "\n" + episodes[0].url;
      if (visited.has(key)) continue;
      visited.add(key);
      const show = {source:row.source, title, year, episodes};
      weight += JSON.stringify(show).length;
      if (weight > 2 * 1024 * 1024) break;
      shows.push(show);
    }
    identify(shows,q);
    const matched = new Set();
    const priority = s => first.has(s.source) && !s.source.startsWith("360") ? 0 : 1;
    for (const show of shows.slice().sort((a,b) => priority(a) - priority(b))) {
      if (!Number.isInteger(show.auto)) continue;
      const url=show.episodes[show.auto].url;
      if (matched.has(url)) delete show.auto;
      else matched.add(url);
    }
    return shows;
  }

  // Group at the native 30s boundaries. Keep tails on crowded feeds and do not
  // collapse two different users posting the same text on one channel.
  function comments(raw, index) {
    if (!raw || !raw.success || !Array.isArray(raw.comments)) throw Error("unavailable");
    const begin = index * 30000, full = raw.completeEpisode === true;
    let start = Number(raw.rangeStartMs), end = Number(raw.rangeEndMs);
    if (!Number.isInteger(start) || start < 0 || start > begin || start % 30000 ||
        !Number.isInteger(end) || end < begin+30000 || end > 86400000 || end % 30000 || end-start > 360000) {
      start=begin; end=begin+30000;
    }
    const groups = new Map();
    for (const c of raw.comments) {
      if (!c || !Number.isFinite(c.time) || typeof c.text !== "string") continue;
      const t = Math.round(c.time * 1000), label = c.text.trim();
      if (t < 0 || t >= 86400000 || !label || label.length > 500 || (!full && (t < start || t >= end))) continue;
      const mode = c.mode === 1 ? 4 : c.mode === 2 ? 5 : 1;
      const rgb = Number.isInteger(c.color) ? c.color & 0xffffff :
        /^#[a-f\d]{6}$/i.test(c.color) ? parseInt(c.color.slice(1),16) : 0xffffff;
      const w = Math.floor(t/30000);
      if (!groups.has(w)) groups.set(w, []);
      groups.get(w).push([t, mode, rgb, label]);
    }
    const rows = [];
    for (const group of groups.values()) {
      group.sort((a,b) => a[0]-b[0]);
      if (group.length <= 1500) rows.push(...group);
      else for(let i=0;i<1500;i++) rows.push(group[Math.floor(i*(group.length-1)/1499)]);
    }
    rows.sort((a,b) => a[0]-b[0]);
    if (full && raw.comments.length && !rows.length) throw Error("invalid file");
    return {full, first:start/30000, last:end/30000-1, rows};
  }

  const pending = new Map(), timers = new Map(), incoming = new Map();
  const out = [], abort = [], skipped = [], previews = [], pauses = {};
  let input, result = null, sent = 0, qqSeq = -1;
  function request(id, url, options) {
    try {
      if (++sent > 512) throw Error("budget");
      const req = requestInfo(id,url,JSON.parse(options),input.method === "search");
      if (!req || (req.cool && ((input.paused || []).includes(req.cool) || pauses[req.cool]))) throw Error("denied");
      pending.set(id,req.cool);
      out.push(req);
    } catch (_) { skipped.push(id); }
  }
  function respond(id,raw) {
    if (!pending.has(id) && !incoming.has(id)) return;
    const cool=pending.get(id);
    pending.delete(id);
    if (cool) {
      const reply = JSON.parse(raw);
      if (reply.status === 403 || reply.status === 429)
        pauses[cool] = Math.min(86400,Math.max(60,Number(reply.retryAfter)||0));
      if (cool === "bili-segment" && (reply.status !== 200 || !reply.bodyBase64 ||
           /(?:json|html)/i.test((reply.headers||{})["content-type"]||""))) raw='{"error":"unavailable"}';
    }
    if (incoming.has(id)) {
      const done = incoming.get(id); incoming.delete(id); done(raw);
    } else globalThis.__dmHttpComplete(id,raw);
  }
  async function readTencent(path) {
    const id = qqSeq--;
    const raw = await new Promise(resolve => {
      incoming.set(id, resolve);
      request(id, "https://" + "dm.video.qq.com/barrage/" + path, "{}");
    });
    const r = JSON.parse(raw);
    if (r.status !== 200) throw Error("unavailable");
    return JSON.parse(r.bodyText);
  }
  async function tencent(id, start) {
    const base = await readTencent("base/" + id);
    if (!base.segment_index) throw Error("manifest");
    const span = Number(base.segment_span);
    const keys = new Set();
    for (const part of Object.values(base.segment_index)) {
      const name = part.segment_name, from = Number(part.segment_start);
      if (!Number.isFinite(from) || from < 0) continue;
      let to = Number(part.segment_end);
      if (!(to>from) && name && name.includes("/")) to=Number(name.slice(name.lastIndexOf("/")+1));
      if (!(to>from) || to-from>3600000) to=from+(span>0 && span<=3600000?span:30000);
      if (to<=start || from>=start+30000) continue;
      if (!/^[\w-]{1,64}(?:\/[\w-]{1,64}){0,3}$/.test(name) || keys.size >= 8) throw Error("segment");
      keys.add(name);
    }
    const all=[];
    for (const name of keys) {
      const segment=await readTencent("segment/"+id+"/"+name);
      if (!Array.isArray(segment.barrage_list)) throw Error("segment");
      for (const entry of segment.barrage_list) {
        if (!entry || typeof entry.content !== "string") continue;
        const time=Number(entry.time_offset);
        if (!(time>=start && time<start+30000)) continue;
        let style=entry.content_style;
        if (typeof style === "string") {try {style=JSON.parse(style);}catch(_){ style=null; }}
        const pos=Number(style && style.position);
        let color=style && style.color;
        if (typeof color === "string" && /^(?:#|0x)?(?:[a-f\d]{2})?[a-f\d]{6}$/i.test(color)) color="#"+color.slice(-6);
        all.push({text:entry.content, time:time/1000, color, mode:pos===2?2:pos===3?1:0});
      }
    }
    return {success:true,comments:all};
  }
  async function run(q) {
    const engine=globalThis.OmniDanmakuEngine;
    if (q.method==="search") {
      const key=String(q.title||"").trim();
      if (!key || key.length>120 || /[\u0000-\u001F\\/?&]|(?:file|content|magnet|data):/i.test(key)) throw Error("title");
      const search={keyword:key};
      if (q.supplement===true) search.ctSupplement=true;
      if (Number.isInteger(q.season) && q.season>0 && q.season<10000) search.season=q.season;
      const r=await engine.search(search);
      if (!r || !r.success) throw Error("catalog");
      return {shows:catalogue(r,q)};
    }
    if (q.method!=="window" || !Number.isInteger(q.index) || q.index<0 || q.index>=2880) throw Error("window");
    const url=page(q.url);
    if (!url) throw Error("page");
    const startMs=q.index*30000;
    const args={url,startMs,endMs:startMs+30000};
    if (/^[1-9]\d{0,17}$/.test(q.tvId)) args.ctTvId=String(q.tvId);
    const raw=address(url).host==="v.qq.com" ? await tencent(tencentId(url),startMs) : await engine.window(args);
    return comments(raw,q.index);
  }

  const random = globalThis.__ctRandom, decode = globalThis.__ctDecode;
  globalThis.DanmakuHost={
    request, abort(id) { if (pending.delete(id)) abort.push(id); },
    timer(id,ms) { if (timers.size<512) timers.set(id,Date.now()+Math.max(1,Number(ms)||1)); },
    clearTimer(id) { timers.delete(id); },
    log(){}, randomBytes(n) { return n>0 && n<=65536 ? random(n) : ""; },
    decodeBase64(value,charset) {
      if (!/^(utf-?8|gbk|gb18030|big5)$/i.test(charset) || value.length>6*1024*1024) return "";
      try { return decode(value,charset); } catch (_) { return ""; }
    },
    group(raw) {
      try {
        if (previews.length>=12 || input.method !== "search") return;
        const shows=catalogue(JSON.parse(raw),input);
        if (shows.length) previews.push(shows);
      } catch (_) {}
    }
  };
  globalThis.ctDanmu={
    begin(json) {
      if (input) throw Error("busy");
      input=JSON.parse(json);
      globalThis.__ctSearchMs=input.supplement ? 3200 : 4800;
      run(input).then(data=>{result=data;},()=>{result={failed:true};});
    },
    tick(events) {
      for (const [id,data] of JSON.parse(events)) respond(id,data);
      for (const id of skipped.splice(0)) {
        if (incoming.has(id)) respond(id,'{"error":"unavailable"}');
        else globalThis.__dmHttpComplete(id,'{"error":"unavailable"}');
      }
      const now=Date.now();
      for (const [id,due] of Array.from(timers)) if (due<=now && timers.delete(id)) globalThis.__dmTimerFire(id);
    },
    take() {
      let wait=skipped.length?0:1000;
      for (const due of timers.values()) wait=Math.min(wait,Math.max(0,due-Date.now()));
      return JSON.stringify({work:out.splice(0),abort:abort.splice(0),groups:previews.splice(0),
        result,pauses,wait});
    }
  };
})();
