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

  // Coordinates follow the mobile provider. Zero means absent, a conflict
  // stays invalid even if a later label happens to match the requested value.
  function agree(a, b) {
    if (a < 0 || b < 0 || a && b && a !== b) return -1;
    return a || b || 0;
  }
  function text(value) {
    const raw = String(value == null ? "" : value);
    return (raw.normalize ? raw.normalize("NFKC") : raw).trim().replace(/\s+/g," ")
      .replace(/^[【\[](?:qq|iqiyi|qiyi|youku|mgtv|tencent|bili|bilibili\d*|imgo|360|sohu|leshi|migu|aiyifan|renren|hanjutv|douban)[】\]] */i, "");
  }
  function key(s) {
    return s.toLowerCase().replace(/[\s.·_\-—:《》()[\]【】,、!?'“”‘’"，。]/g, "");
  }
  function numeral(s) {
    if (/^\d+$/.test(s)) return +s;
    const digits = "零一二三四五六七八九";
    let total = 0, cur = 0, last = 10000;
    for (const c of s.replace(/两/g,"二").replace(/〇/g,"零")) {
      const n = digits.indexOf(c);
      if (n >= 0) cur = cur * 10 + n;
      else {
        const unit = {十:10,百:100,千:1000}[c];
        if (!unit || unit >= last || cur > 9 || !cur && !(unit === 10 && !total)) return -1;
        total += (cur || 1) * unit;
        last = unit;
        cur = 0;
      }
    }
    return cur >= last ? -1 : total + cur;
  }
  const tech = "(?:[248]k|(?:720|1080|2160)p|hd|bd|蓝光|超清|高清|标清|hdr(?:10\\+?)?|web-?dl|hevc|[hx]26[45])";
  function badges(title) {
    const extra = title ? "|完结|全\\d{1,4}[集期]|更新至第?\\d{1,4}[集期]" : "";
    const tag = "[(\\[【] *(?:" + tech + "(?:[ ._-]+" + tech + "){0,5}|(?:国语|粤语)?中字|双语" + extra + ") *[)\\]】]";
    return new RegExp("^" + tag + " *|(?:" + tag + "|[ ._-]+" + tech + ")$","i");
  }
  const titleTags = badges(true), mediaTags = badges(false);
  const seasons = /第 *([零〇一二三四五六七八九十两百千\d]{1,8}) *[季部辑]|(?<![a-z0-9])(?:season|s) *(\d{1,3})(?=e\d|[^a-z0-9]|$)/ig;
  const dates = /(?<!\d)(?:第 *|ep? *)?(?:((?:19|20)\d{2})(?:[-./年](\d{1,2})[-./月](\d{1,2})日?|(\d{2})(\d{2}))|(\d{2})(\d{2})(\d{2}))(?!\d)期?/ig;
  const ordinal = /(?<![0-9.])(?:第 *([0-9零〇一二两三四五六七八九十百千]{1,8}) *([集话話期])|(\d{1,5}) *([集话話期])|(?<![a-z])(?:episode|ep|e|#) *(\d{1,5})(?!\d))/ig;
  const section = /((?:第 *)?[0-9零〇一二两三四五六七八九十百千]{1,8} *期 *[上中下]) *\( *([0-9零〇一二两三四五六七八九十百千]{1,8}) *\)/g;
  const range = /(?:\d|[集期话話]) *(?:-|~|至|\/|、|和|&|\+|\.) *(?:第|ep?)? *\d|[上中下][() /]*[上中下]|合集|全集|合辑|全\d+集/i;
  const specials = /七福陪看记|超前营业|超前彩蛋|直播回放|正片加码|还有加更|裸加更|首映篇|送机篇|陪看记|沉浸|纯享|回顾|花絮|番外|先导|预告|超前|加更|抢鲜|抢先|特辑|彩蛋|未删减|导演剪辑|加长|删减|精编|精简版|助听版|加友站|真心话|片段|特别篇|剧场版|解说|解读|会员版|幕后|衍生|特别版|下期看点|未播|(?<![a-z])(?:sp|ova|oad|pv|trailer)(?![a-z])/ig;
  const feature = /^(?:电影正片|正片|feature|full movie|[248]k|(?:720|1080|2160)p|hd|bd|蓝光|超清|高清|标清)(?: *(?:国语|粤语|原声|中字)版?)?$/i;
  function untag(value, pattern) {
    for (;;) {
      const stripped = value.replace(pattern,"").trim();
      if (!stripped || stripped === value) return value;
      value = stripped;
    }
  }
  function seasonOf(value) {
    let number = 0;
    for (const m of value.matchAll(seasons)) {
      const v = numeral(m[1] || m[2]);
      if (v <= 0 || v > 999) return -1;
      number = agree(number, v);
    }
    return number;
  }
  function showInfo(value, date) {
    let title = text(value).replace(/【[^【】]{0,48}】 *from +[\w.&+ -]{1,96}$/i,"").trim();
    const stamp = /^((?:19|20)\d\d)(?=$|[-./年])/.exec(text(date));
    let year = stamp ? +stamp[1] : 0;
    for (;;) {
      title = untag(title,titleTags);
      const suffix = /[(\[【] *((?:19|20)\d\d|n\/a|0)? *[)\]】]$/i.exec(title);
      if (!suffix || !suffix.index) break;
      if (+suffix[1] > 0) year = agree(year,+suffix[1]);
      title = title.slice(0,suffix.index).trim();
    }
    title = title.replace(/^《([^《》]+)》$/,"$1").trim();
    const base = title.replace(seasons,"").trim();
    return {title, base, name:key(base), year, season:seasonOf(title),
      first:/(?:第 *(?:一|0*1) *季|(?:s|season) *0*1)$/i.test(title)};
  }
  function cleanLabel(value, info) {
    const label = untag(text(value).replace(/\.(?:mp4|mkv|avi|mov|ts|m4v|webm|flv)$/i,""),mediaTags);
    for (const name of [info.title,info.base]) {
      if (!name) continue;
      for (const prefix of [name, "《"+name+"》"]) {
        if (!label.toLowerCase().startsWith(prefix.toLowerCase())) continue;
        const tail = label.slice(prefix.length);
        const bare = /^[ ._·:—-]+(\d{1,3}[集话話期]?(?: *[上中下]| *\([上中下]\))?)$/.exec(tail);
        if (bare) return bare[1];
        const rest = tail.replace(/^[ ._·:—-]+/,"");
        if (/^(?:第 *[0-9零〇一二两三四五六七八九十百千]{1,8} *[集话話期]|(?:episode|ep|e|#) *\d|s\d+ *e\d)/i.test(rest)) return rest;
        const d = tail.trim().matchAll(dates).next().value;
        if (d && d.index === 0) return tail.trim();
      }
    }
    return label;
  }
  function day(y, m, d) {
    if (m < 1 || m > 12 || d < 1 || d > new Date(Date.UTC(y || 2000,m,0)).getUTCDate()) return -1;
    return y * 10000 + m * 100 + d;
  }
  function identity(label, year) {
    const season = seasonOf(label);
    let s = label.replace(seasons," ").trim().replace(/^第 *0+ *集 +(?=第 *[0-9零〇一二两三四五六七八九十百千]{1,8} *期)/,"");
    let date = 0, short = 0, issue = 0, serial = 0, part = "", piece = 0, invalid = season < 0;
    const shortDay = /^(\d\d)(\d\d)(?=第 *[0-9零〇一二两三四五六七八九十百千]{1,8} *期)/.exec(s);
    if (shortDay) {
      short = day(0,+shortDay[1],+shortDay[2]);
      s = s.slice(4);
    }
    s = s.replace(section, (_, prefix, digits) => {
      const n = numeral(digits);
      piece = agree(piece, n > 0 && n <= 99 ? n : -1);
      return prefix;
    });
    function takePart(end) {
      const m = /^ *(?:[(\[【] *([上中下]) *[)\]】]|([上中下])(?:半场|半|集|期|部|篇)?(?=$|[ :、,;。)\]】]))/.exec(s.slice(end));
      if (m) {
        const v = m[1] || m[2];
        if (part && part !== v) invalid = true;
        part = v;
      }
    }
    for (const m of s.matchAll(dates)) {
      const y = m[6] ? 2000 + +m[6] : +m[1];
      const i = m[6] ? 7 : m[2] ? 2 : 4;
      date = agree(date, m[6] && y !== year ? -1 : day(y,+m[i],+m[i+1]));
      takePart(m.index + m[0].length);
    }
    s = s.replace(dates," ").trim();
    if (short && date) {
      if (date % 10000 !== short) invalid = true;
      short = 0;
    }
    if (date < 0 || short < 0 || piece < 0 || range.test(s)) invalid = true;
    const datedHalf = date > 0 && /^[上中下] *: *\S/.test(s);
    if (datedHalf) takePart(0);
    const tags = s.toLowerCase().match(specials) || [];
    const edition = tags[0] || "";
    if (tags.length > 1) invalid = true;
    for (const m of s.matchAll(ordinal)) {
      if (m.index && !serial && !issue && !edition && !date) {
        const prefix = key(s.slice(0,m.index));
        if (prefix && prefix !== "正片") invalid = true;
      }
      const n = numeral(m[1] || m[3] || m[5]);
      if (n <= 0 || n > 99999) invalid = true;
      if ((m[2] || m[4]) === "期") issue = agree(issue,n);
      else serial = agree(serial,n);
      takePart(m.index+m[0].length);
    }
    if (!issue && !serial && !date) {
      const leading = /^(\d{1,5})(?=$|[ :、(上中下])/.exec(s);
      if (leading) {
        serial = +leading[1];
        takePart(leading[0].length);
        s = s.slice(leading[0].length);
      }
    }
    if (issue < 0 || serial < 0 || (issue && serial)) invalid = true;
    const caption = issue > 0 && /^[(\[【]? *(?:第 *)?[0-9零〇一二两三四五六七八九十百千]{1,8} *期 *(?:[(\[【]? *[上中下] *[)\]】]?)? *[)\]】]? *: *\S/.test(s);
    s = s.replace(ordinal," ");
    let detail = key(part ? s.split(part).join("") : s);
    if (issue && detail === "正片") detail = "";
    const plain = !invalid && !serial && !piece && !edition && (!detail || caption);
    return {date, short, issue, serial, part, piece, season, edition, detail, datedHalf, invalid, plain};
  }
  function matches(a, b, season) {
    if (a.invalid || b.invalid || (b.season && b.season !== season) ||
        a.edition !== b.edition || a.part !== b.part || a.piece !== b.piece) return false;
    if (a.short || b.short) {
      if (!a.issue || a.issue !== b.issue || !a.plain || !b.plain) return false;
      const left = a.short || a.date % 10000, right = b.short || b.date % 10000;
      return !left || left === right;
    }
    if (a.date || b.date) {
      if (a.date !== b.date && (a.date || !a.issue || a.issue !== b.issue)) return false;
      if (agree(a.issue,b.issue) < 0 || a.serial !== b.serial) return false;
      if (b.datedHalf && a.date === b.date && a.part && !a.edition &&
          !b.issue && !a.serial && !a.detail) return true;
      if (a.plain && b.plain && b.issue && (a.issue === b.issue || a.date === b.date && a.part)) return true;
      // A date without a part does not identify one of several same-day issues,
      // including when a provider has returned only one of those issues so far.
      if (a.date && !a.issue && !a.part && b.issue) return false;
      return a.detail === b.detail;
    }
    if (a.issue !== b.issue || a.serial !== b.serial) return false;
    if (a.edition) return a.detail === b.detail;
    return !!(a.issue || a.serial) && (!a.detail || !b.detail || a.detail === b.detail);
  }
  function withHint(target, hints, info, season) {
    if (!target.plain || !target.date || target.issue || !Array.isArray(hints)) return target;
    let issue = 0;
    const elsewhere = new Set();
    for (const label of hints.slice(0,128)) {
      if (typeof label !== "string" || label.length > 128 || !label.includes("期")) continue;
      const row = identity(cleanLabel(label,info),info.year);
      if (!row.plain || !row.date || !row.issue || target.part !== row.part ||
          row.season && row.season !== season) continue;
      if (target.date !== row.date) elsewhere.add(row.issue);
      else issue = agree(issue,row.issue);
    }
    if (issue < 0 && !target.part) return {...target,invalid:true};
    return issue > 0 && !elsewhere.has(issue) ? {...target,issue} : target;
  }
  function selectEpisode(show, info, wanted, target, season, isFilm) {
    const pages = new Map(), conflicts = new Set();
    let selected = -1, fallback = -1;
    let allowIssue = !isFilm && target.date && target.issue && target.plain;
    for (let i=0; i<show.episodes.length; i++) {
      const page = show.episodes[i];
      const row = cleanLabel(page.title,info);
      if (!row || row === "未标集号") continue;
      if (pages.has(page.url)) {
        if (row === pages.get(page.url)) continue;
        conflicts.add(page.url);
      }
      pages.set(page.url,row);
      let hit;
      if (isFilm) {
        const name = showInfo(row);
        hit = feature.test(row) || (agree(wanted.year,name.year) >= 0 && key(name.title) === key(wanted.title));
      } else {
        const other = identity(row,wanted.year);
        hit = matches(target,other,season);
        if (allowIssue && (!other.season || other.season === season) &&
            target.part === other.part && !other.edition && other.issue > 0) {
          if (other.short && other.issue === target.issue) allowIssue = false;
          else if (other.date && (other.issue === target.issue && other.date !== target.date ||
                   target.part && other.date === target.date && other.issue !== target.issue)) allowIssue = false;
          else if (!other.date && !other.short && other.issue === target.issue && other.plain) {
            if (fallback >= 0) allowIssue = false;
            fallback = i;
          }
        }
      }
      if (!hit) continue;
      if (selected !== -1) return -1;
      selected = i;
    }
    if (selected < 0 && allowIssue) selected = fallback;
    return selected < 0 || conflicts.has(show.episodes[selected].url) ? -1 : selected;
  }
  function identify(shows, q) {
    const wanted = showInfo(q.title,q.year);
    if (!wanted.name || q.generated || wanted.year < 0 || String(q.episode || "").length > 512) return;
    const label = cleanLabel(q.episode,wanted);
    let target = identity(label,wanted.year);
    const season = agree(agree(wanted.season,target.season),Number(q.season) || 0);
    if (season < 0 || season > 999 || target.invalid) return;
    target = withHint(target,q.hints,wanted,season);
    if (target.invalid) return;
    const movie = q.movie && (!label || feature.test(label) || key(wanted.title) === key(label));
    const firstSeason = season === 1 && (wanted.first ||
      !wanted.season && (/^(?:第 *(?:一|0*1) *季|s0*1(?=e\d|[ ._-]))/i.test(label) ||
        !target.season && q.season === 1));
    const pool = new Map();
    for (const show of shows) {
      const info = showInfo(show.title,show.year);
      if (info.name !== wanted.name || info.season < 0 || agree(info.year,wanted.year) < 0) continue;
      const sameYear = wanted.year > 0 && info.year === wanted.year;
      const alias = !season && info.season === 1 && info.first || firstSeason && !info.season;
      if (info.season !== season && !(sameYear && alias)) continue;
      const score = (sameYear ? 4 : 0) + (info.season === season ? 2 : 1);
      const current = pool.get(show.source);
      if (!current || score > current.score) pool.set(show.source,{show,info,score});
      else if (score === current.score) current.show = null;
    }
    for (const {show,info} of pool.values()) {
      if (!show) continue;
      const found = selectEpisode(show,info,wanted,target,season || info.season,movie);
      if (found >= 0) show.auto = found;
    }
  }
  function catalogue(raw,q) {
    const shows = [], visited = new Set();
    let weight = 0;
    for (const row of (raw.animes || []).slice(0,64)) {
      if (!row || !(first.has(row.source) || extra.has(row.source)) || !Array.isArray(row.__episodes)) continue;
      const title = text(row.animeTitle).slice(0,240);
      if (!title || row.__episodes.length > 2000) continue;
      const year = showInfo(title,/^(?:19|20)\d\d(?:$|[-./年])/.test(text(row.startDate)) ? row.startDate : row.year).year;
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
      const raw=String(q.title||"");
      if (raw.length > 120 || /[\u0000-\u001f\\/?&\u007f]/.test(raw)) throw Error("title");
      const key=showInfo(raw,q.year).title;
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
