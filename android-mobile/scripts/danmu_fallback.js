// SPDX-License-Identifier: AGPL-3.0-only
// Local catalogue expansion for the pinned Old engine. None of these requests are
// part of the normal first pass. Keep raw payloads, user data and aliases out of the bridge.
const ctDigits = x => (typeof x === "string" || Number.isSafeInteger(x)) && /^[1-9][0-9]{0,17}$/.test(x);
const ctText = x => typeof x === "string" ? x.trim() : "";
const ctYear = x => /^(?:19|20)\d{2}$/.test(String(x)) ? String(x) : "";
const ctName = x => ctText(x).toLowerCase().replace(/[ 《》·：:()（）._-]/g, "");
const ctRows = value => Array.isArray(value) ? value : [];
const ctMiguPage = "https://v3-sc.miguvideo.com/program/v4/cont/content-info/";
const ctMiguFeed = "https://webapi.miguvideo.com/gateway/live_barrage/videox/barrage/v2/list/";
const ctHjPage = "https://hxqapi.hiyun.tv/api/danmu/playItem/list?";
const ctRrPage = "https://static-dm.qwdjapp.com/v1/produce/danmu/EPISODE/";

// Use the native title/year/season matcher for the final decision. Limit detail
// fan-out even if a provider returns hundreds of partial matches or repeats.
function ctClosest(rows, keyword, label) {
    const query = ctName(keyword);
    return ctRows(rows).filter(row => {
        const value = ctName(row && label(row));
        return value && (value.includes(query) || query.includes(value) && value.length >= 2);
    }).sort((a, b) => {
        // Honour provider ranking among partial hits, e.g. a long official title
        // with season and subtitle must not lose to a shorter unrelated listing.
        const cost = row => ctName(label(row)) === query ? 0 : 1;
        return cost(a) - cost(b);
    }).slice(0, 2);
}

async function ctGet(url, options) {
    const reply = await $(url, {retries: 0, ...options});
    if (!reply || reply.status !== 200 || reply.data == null) throw Error("Incomplete response");
    return reply.data;
}

function ctShow(source, title, year, links) {
    if (!ctText(title) || title.length > 180 || !Array.isArray(links) || links.length > 1500) return null;
    const episodes = [];
    for (const row of links) {
        if (!row || !ctText(row.url) || row.url.length > 1024 || !ctText(row.title) || row.title.length > 400) continue;
        episodes.push({episodeTitle: row.title.trim(), url: row.url});
    }
    if (!episodes.length) return null;
    const date = ctYear(year);
    return {source, animeTitle: title.trim() + (date ? "(" + date + ")" : ""), startDate: date,
        episodeCount: episodes.length, __episodes: episodes};
}

async function ctMiguDetail(id) {
    if (!ctDigits(id)) return;
    const json = await ctGet(ctMiguPage + id + "/1");
    const album = json && json.body && json.body.data;
    if (!album || !ctText(album.name)) return;
    const series = ctDigits(album.epsID) ? album.epsID : id;
    const entries = ctRows(album.datas);
    // No playlist may mean a single film. Do not silently substitute a trailer.
    const rows = entries.length ? entries : album.playing && String(album.playing.pID) === String(id)
        ? [{...album.playing, name: album.name}] : [];
    const links = [];
    for (const item of rows) {
        if (!item || !ctDigits(item.pID) || item.isPrevue === true || Number(item.isPrevue) === 1) continue;
        // Preserve MMDD before the issue so the matcher can reject conflicting dates.
        const title = ctText(item.name);
        links.push({title, url: ctMiguFeed + series + "/" + item.pID});
    }
    return ctShow("migu", album.name, album.year, links);
}

async function ctSohuDetail(item) {
    const id = item.mediaId;
    if (!ctDigits(id)) return;
    const album = await ctGet("https://pl.hd.sohu.com/videolist?playlistid=" + id, {
        encoding: "gbk", headers: {Referer: "https://tv.sohu.com/"}});
    if (!album || !Array.isArray(album.videos) || ctName(album.albumName) !== ctName(item.title)) return;
    const links = album.videos.map(row => {
        if (!row || !ctDigits(row.vid)) return null;
        const title = ctText(row.video_name || row.name);
        return {title, url: "https://tv.sohu.com/item/" + id + ".html?vid=" + row.vid};
    });
    return ctShow("sohu", item.title, item.year, links);
}

async function ctLeDetail(item) {
    if (!ctDigits(item.mediaId)) return;
    const pid = String(item.mediaId);
    // The static page shows the first 50 only. The public series endpoint has
    // explicit episode and video IDs, including later pages and preview flags.
    const page = async n => {
        const result = await ctGet("https://d-api-m.le.com/detail/episode?pid=" + pid
            + "&platform=pc&page=" + n + "&pagesize=50&type=1");
        const json = typeof result === "string" ? JSON.parse(result) : result;
        const data = json && json.data;
        if (Number(json.code) !== 200 || !data || Number(data.current_page) !== n
                || Number(data.page_size) !== 50 || !ctDigits(data.total)
                || !Array.isArray(data.list) || data.list.length > 50) throw Error("Invalid Leshi page");
        return data;
    };
    const first = await page(1);
    const total = Number(first.total);
    const pages = [first];
    // A partial result is usable, but never infer the missing episodes by position.
    const until = Math.min(6, Math.ceil(total / 50));
    for (let n = 2; n <= until; n += 2) {
        const tasks = [page(n)];
        if (n < until) tasks.push(page(n + 1));
        pages.push(...await ctSettled(tasks));
    }
    const seen = new Set(), links = [];
    for (const data of pages) {
        if (Number(data.total) !== total) continue;
        for (const row of data.list) {
            if (!row || String(row.pid) !== pid || !ctDigits(row.vid) || Number(row.isyugao) !== 0
                    || !row.video_type || row.video_type["180001"] !== "正片") continue;
            const title = item.type === "电影" && total === 1 ? "正片"
                : ctDigits(row.episode) && Number(row.episode) <= 9999 ? "第" + row.episode + "集" : "";
            const key = row.vid + "/" + title;
            if (!title || seen.has(key)) continue;
            seen.add(key);
            links.push({url: "https://www.le.com/ptv/vplay/" + row.vid + ".html", title});
        }
    }
    return ctShow("leshi", item.title, item.year, links);
}

async function ctRenrenDetail(item) {
    if (!ctDigits(item.mediaId)) return;
    const source = dc("renren").instance;
    const detail = await source.getWebDramaDetailFallback(item.mediaId);
    if (!detail || !Array.isArray(detail.episodeList)) return;
    const info = detail.dramaInfo || {};
    const links = detail.episodeList.map(row => {
        if (!row || !ctDigits(row.sid)) return null;
        const title = ctText(row.title) || (ctDigits(row.episodeNo) ? "第" + row.episodeNo + "集" : "");
        return {title, url: ctRrPage + row.sid};
    });
    return ctShow("renren", item.title, info.year || item.year, links);
}

async function ctHanjuDetail(item) {
    if (![item.sid, item.tvSid].every(id => !id || /^[\w-]{1,92}$/.test(id))) return;
    const payload = await dc("hanjutv").instance.buildAnimePayload(item);
    if (!payload || !payload.summary) return;
    const year = (payload.summary.startDate || "").slice(0, 4);
    const links = ctRows(payload.links).map(row => {
        if (!row || !row.url) return null;
        const refs = Tp(row.url).refs;
        if (!refs.length || refs.some(ref => !/^[\w-]{1,92}$/.test(ref.id))) return null;
        const params = refs.map(ref => (ref.preferTv ? "eid=" : "pid=") + ref.id);
        return {title: row.title, url: ctHjPage + params.join("&")};
    });
    return ctShow("hanjutv", item.name, year, links);
}

async function ctAiyifanDetail(item) {
    if (!/^[\w-]{1,80}$/.test(item.mediaId)) return;
    const entries = await dc("aiyifan").instance.getEpisodes(item.mediaId);
    const links = ctRows(entries).map(row => row && ({url: row.link, title: row.title}));
    return ctShow("aiyifan", item.title, item.year, links);
}

// A Douban entry is a locator only. Pass a validated public ID to a known
// built-in provider. Never request the URI, an arbitrary redirect or a poster.
async function ctVendor(vendor, detail, movie, migu) {
    if (!vendor || !ctText(vendor.uri) || vendor.uri.length > 2048) return;
    if (vendor.id === "miguvideo") {
        const found = /"contentID"\s*:\s*"([1-9]\d{0,17})"/.exec(decodeURIComponent(vendor.uri));
        return found ? migu(found[1]) : null;
    }
    const uri = new URL(vendor.uri);
    let platform, id;
    switch (vendor.id) {
        case "qq": platform = "tencent"; id = uri.searchParams.get("cid"); break;
        case "youku": platform = "youku"; id = uri.searchParams.get("showid"); break;
        case "iqiyi": platform = "iqiyi"; id = uri.searchParams.get("tvid"); break;
        case "bilibili": platform = "bilibili"; id = uri.pathname.split("/").pop(); break;
        default: return;
    }
    if (!id || !/^[\w-]{1,80}$/.test(id)) return;
    if (platform === "iqiyi" && movie) id = "movie_" + id;
    if (platform === "bilibili") {
        if (!ctDigits(id)) return;
        id = "ss" + id;
    }
    const year = ctYear(detail.year);
    const type = movie ? "电影" : ctRows(detail.genres).includes("真人秀") ? "综艺" : "电视剧";
    const programmes = [], local = new Map();
    await dc(platform).instance.handleAnimes([{provider: platform, mediaId: id,
        title: detail.title, year, type}], detail.title, programmes, local);
    const rows = ctSnapshot(programmes, local);
    if (rows.length !== 1 || !rows[0].__episodes.length) return;
    const row = rows[0];
    row.source = "douban-" + platform;
    return row;
}

async function ctDouban(keyword, migu) {
    const endpoint = "https://m.douban.com/rexxar/api/v2/";
    const options = {headers: {Referer: "https://m.douban.com/movie/"}};
    const result = await ctGet(endpoint + "search?q=" + encodeURIComponent(keyword) + "&start=0&count=20&type=movie", options);
    const subjects = ctRows(result.subjects && result.subjects.items).concat(ctRows(result.smart_box));
    const seen = new Set(), tasks = [];
    for (const item of subjects) {
        if (!item || item.layout !== "subject" || !ctDigits(item.target_id) || seen.has(item.target_id)
                || !["电视剧", "电影"].includes(item.type_name) || !item.target
                || ctName(item.target.title) !== ctName(keyword)) continue;
        seen.add(item.target_id);
        tasks.push((async () => {
            const movie = item.type_name === "电影";
            const detail = await ctGet(endpoint + (movie ? "movie/" : "tv/") + item.target_id + "?for_mobile=1", options);
            if (!detail || String(detail.id) !== String(item.target_id) || ctName(detail.title) !== ctName(keyword)) return [];
            return ctSettled(ctRows(detail.vendors).slice(0, 4).map(v => ctVendor(v, detail, movie, migu)));
        })());
        if (tasks.length >= 2) break;
    }
    return [].concat(...await ctSettled(tasks));
}

async function ctSettled(work) {
    const results = await Promise.allSettled(work);
    return results.filter(x => x.status === "fulfilled" && x.value).map(x => x.value);
}

async function ctSupplement(keyword) {
    if (!keyword || keyword.length > 120 || /[\\/\u0000-\u001f]/.test(keyword))
        return {success: false, animes: []};
    const details = new Map();
    function migu(id) {
        id = String(id);
        if (!details.has(id)) details.set(id, ctMiguDetail(id));
        return details.get(id);
    }
    const collect = async (key, detail) => {
        const provider = dc(key).instance;
        const found = key === "renren" ? await provider.performWinSearch(keyword) : await provider.search(keyword);
        const selected = ctClosest(found, keyword, row => row.title || row.name);
        const rows = await ctSettled(selected.map(detail));
        if (rows.length && !closed && globalThis.DanmakuHost && typeof DanmakuHost.group === "function") {
            rows.forEach((row, index) => { row.animeId = "extra-" + key + "-" + index; });
            try { DanmakuHost.group(JSON.stringify({success: true, animes: rows})); } catch {}
        }
        return rows;
    };
    let closed = false;
    const work = [
        collect("sohu", ctSohuDetail),
        collect("migu", row => migu(row.epsId)),
        collect("leshi", ctLeDetail),
        collect("hanjutv", ctHanjuDetail),
        collect("renren", ctRenrenDetail),
        ctDouban(keyword, migu),
        collect("aiyifan", ctAiyifanDetail),
    ];
    let timer;
    try {
        const stop = new Promise(done => {
            timer = setTimeout(() => done([]), Math.min(3200, globalThis.__ctSearchMs || 3200));
        });
        const groups = await ctSettled(work.map(p => Promise.race([p, stop])));
        const animes = [], keys = new Set();
        let count = 0;
        for (const group of groups) for (const show of group) {
            if (!show || !show.__episodes.length || count + show.__episodes.length > 2800) continue;
            const identity = show.source + "\n" + show.animeTitle + "\n" + show.__episodes[0].url;
            if (keys.has(identity)) continue;
            keys.add(identity);
            count += show.__episodes.length;
            animes.push(show);
        }
        return {success: true, animes};
    } finally {
        closed = true;
        if (timer != null) clearTimeout(timer);
    }
}

function ctComment(seconds, text, mode, color) {
    if (typeof seconds !== "number" && !(typeof seconds === "string" && /^\d{1,5}(?:\.\d+)?$/.test(seconds))) return null;
    const time = Number(seconds);
    if (!Number.isFinite(time) || time < 0 || time >= 86400 || !ctText(text) || text.length > 500) return null;
    let rgb = typeof color === "string" && /^#?[a-fA-F0-9]{6}$/.test(color)
        ? parseInt(color.replace("#", ""), 16) : Number(color);
    if (color == null || color === "" || !Number.isInteger(rgb) || rgb < 0 || rgb > 0xffffff) rgb = 0xffffff;
    return {time, text: text.trim(), mode: Number(mode) === 5 ? 5 : Number(mode) === 4 ? 4 : 1, color: rgb};
}

function ctBlock(ms, seconds) {
    const begin = Math.floor(ms / (seconds * 1000)) * seconds;
    return {segment_start: begin, segment_end: begin + seconds};
}

async function ctMiguSegment(id, part) {
    const response = await ctGet(ctMiguFeed + id + "/" + part.segment_start + "/" + part.segment_end + "/020",
        {headers: {appCode: "miguvideo_default_h5"}});
    const decoded = typeof response === "string" ? JSON.parse(await rh(response)) : response;
    if (!decoded.body || !Array.isArray(decoded.body.result)) throw Error("Incomplete Migu segment");
    return decoded.body.result.map(r => r && ctComment(r.playtime, r.msg, 1, r.textcolor));
}

async function ctLeSegment(id, part) {
    const callback = "vjs_" + Date.now();
    const reply = await ctGet("https://hd-my.le.com/danmu/list?vid=" + id + "&start=" + part.segment_start
        + "&end=" + part.segment_end + "&callback=" + callback);
    const match = typeof reply === "string" && /^vjs_(\d+)\(([\s\S]*)\);?\s*$/.exec(reply.trim());
    if (!match || "vjs_" + match[1] !== callback) throw Error("Invalid Leshi envelope");
    const data = JSON.parse(match[2]);
    if (Number(data.code) !== 200 || !data.data || !Array.isArray(data.data.list)) throw Error("Invalid Leshi segment");
    const positions = dc("leshi").instance.positionMap;
    return data.data.list.map(r => r && ctComment(r.start, r.txt, positions[r.position], r.color));
}

async function ctSohuSegment(id, part) {
    const [album, video] = id.split("/");
    const body = await ctGet("https://api.danmu.tv.sohu.com/dmh5/dmListAll?act=dmlist_v2&vid=" + video
        + "&aid=" + album + "&pct=2&time_begin=" + part.segment_start + "&time_end=" + part.segment_end
        + "&dct=1&request_from=h5_js", {headers: {Referer: "https://tv.sohu.com/"}});
    if (Number(body.status) !== 1 || !body.info || !Array.isArray(body.info.comments)
        || body.info.vid && String(body.info.vid) !== video) throw Error("Invalid Sohu segment");
    return body.info.comments.map(r => {
        if (!r) return null;
        const style = r.t || {};
        const color = /^\d+$/.test(style.c) ? Number(style.c) : style.c;
        return ctComment(r.v, r.c, dc("sohu").instance.positionMap[style.p], color);
    });
}

async function ctHjSegment(ids, part) {
    const provider = dc("hanjutv").instance;
    const start = part.segment_start * 1000, end = part.segment_end * 1000;
    async function channel(field) {
        const tv = field.startsWith("eid=");
        let axis = start, last = 0;
        const rows = [];
        for (let n = 0; n < 4 && axis < end; ++n) {
            const query = field + "&prevId=" + last + "&fromAxis=" + axis + "&toAxis=" + end + "&offset=0";
            const reply = tv ? await provider.tvGet("/api/v1/bulletchat/episode/get?" + query)
                : await ctGet(ctHjPage + query, {headers: provider.getDanmuHeaders()});
            const batch = reply && (tv ? reply.bulletchats : reply.danmus);
            if (!Array.isArray(batch)) throw Error("Incomplete Hanju segment");
            for (const row of batch) {
                if (row && (Number.isSafeInteger(row.t) || /^\d{1,8}$/.test(ctText(row.t))) &&
                    Number(row.t) >= start && Number(row.t) < end)
                    rows.push(ctComment(Number(row.t) / 1000, row.con, row.tp === 2 ? 5 : row.tp, Number(row.sc)));
            }
            if (Number(reply.more) !== 1 || !Number.isSafeInteger(+reply.nextAxis) || +reply.nextAxis <= axis) break;
            axis = +reply.nextAxis;
            if (Number.isSafeInteger(+reply.lastId) && +reply.lastId > last) last = +reply.lastId;
        }
        return rows;
    }
    const groups = await ctSettled(ids.split("&").map(channel));
    if (!groups.length) throw Error("Hanju segment unavailable");
    // Only cross-check the two mirrors of one confirmed episode. Repeated reactions
    // inside a single stream are intentional and remain subject to the viewer's filter.
    const primary = groups[0];
    if (groups.length < 2) return primary;
    const key = row => Math.round(row.time * 1000) + "\n" + row.text;
    const known = new Set(primary.filter(Boolean).map(key));
    return primary.concat(groups[1].filter(row => row && !known.has(key(row))));
}

// These two services publish one comment document, not media or segment manifests.
// Send a bounded, normalized list to the active provider once, never the raw JSON.
async function ctCommentFile(source, url) {
    let rows;
    if (source === "renren") {
        const reply = await ctGet(url);
        const raw = Array.isArray(reply) ? reply : reply.data;
        if (!Array.isArray(raw)) throw Error("Invalid Renren data");
        rows = raw.map(row => {
            if (!row || typeof row.p !== "string") return null;
            const fields = row.p.split(",");
            return ctComment(fields[0], row.d || row.content, fields[1], Number(fields[3]));
        });
    } else {
        const provider = dc("aiyifan").instance;
        const key = provider.parseEpisodeLink(url);
        if (!key || !key.videoId) throw Error("Invalid episode");
        const {data} = await provider.signingProvider.signedGetJson(provider.DANMU_API, {
            mediaKey: key.mediaKey, videoId: key.videoId, videoType: key.videoType
        });
        if (!data || !data.data || !Array.isArray(data.data.list)) throw Error("Invalid Aiyifan data");
        rows = data.data.list.map(row => row && ctComment(row.second, row.contxt || row.content,
            row.position === 1 ? 5 : 1, row.color));
    }
    const valid = rows.filter(Boolean);
    if (rows.length && !valid.length) throw Error("Invalid comments");
    valid.sort((a, b) => a.time - b.time);
    const limit = 12000;
    // Every active second fits for shorter programmes. For longer ones, at
    // most 2,880 half-minute windows share the full-episode budget.
    const span = valid.length && Math.round(valid[valid.length - 1].time * 1000) >= limit * 1000 ? 30000 : 1000;
    const selected = ctMobileSample(valid, limit, span);
    return {success: true, completeEpisode: true, comments: Nx({comments: selected})};
}

// The episode reference is checked in Java and parsed again here. No third-party
// response can select an HTTP host, supply a callback, or expand the time interval.
async function ctSupplementWindow(url, startMs, endMs) {
    let id, seconds, fetchPart;
    let found = /^https:\/\/webapi\.miguvideo\.com\/gateway\/live_barrage\/videox\/barrage\/v2\/list\/([1-9]\d{0,17}\/[1-9]\d{0,17})$/.exec(url);
    if (found) {
        id = found[1];
        seconds = 30;
        fetchPart = ctMiguSegment;
    } else if ((found = /^https:\/\/tv\.sohu\.com\/item\/([1-9]\d{0,17})\.html\?vid=([1-9]\d{0,17})$/.exec(url))) {
        id = found[1] + "/" + found[2];
        seconds = 60;
        fetchPart = ctSohuSegment;
    } else if ((found = /^https:\/\/www\.le\.com\/ptv\/vplay\/([1-9]\d{0,17})\.html$/.exec(url))) {
        id = found[1];
        seconds = 300;
        fetchPart = ctLeSegment;
    } else if ((found = /^https:\/\/hxqapi\.hiyun\.tv\/api\/danmu\/playItem\/list\?(pid=[\w-]{1,92}(?:&eid=[\w-]{1,92})?|eid=[\w-]{1,92})$/.exec(url))) {
        id = found[1];
        seconds = 60;
        fetchPart = ctHjSegment;
    } else if (/^https:\/\/static-dm\.qwdjapp\.com\/v1\/produce\/danmu\/EPISODE\/[1-9]\d{0,17}$/.test(url)) {
        return ctCommentFile("renren", url);
    } else if (/^https:\/\/www\.yfsp\.tv\/play\/[\w-]{1,80}\?id=[\w-]{1,80}&videoId=[1-9]\d{0,17}&videoType=\d{1,3}$/.test(url)) {
        return ctCommentFile("aiyifan", url);
    } else {
        return null;
    }
    const parts = [ctBlock(startMs, seconds)];
    if (parts[0].segment_end * 1000 < endMs) parts.push(ctBlock(endMs - 1, seconds));
    const data = await Promise.all(parts.map(async part => {
        const rows = await fetchPart(id, part);
        const parsed = rows.filter(Boolean);
        if (rows.length && !parsed.length) throw Error("Invalid segment contents");
        // Providers with inclusive end times can repeat a boundary comment.
        return parsed.filter(row => Math.round(row.time * 1000) >= part.segment_start * 1000 &&
            Math.round(row.time * 1000) < part.segment_end * 1000);
    }));
    return ctMobileWindows(data, parts, startMs, endMs);
}
