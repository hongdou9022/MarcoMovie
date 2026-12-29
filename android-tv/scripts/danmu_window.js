// SPDX-License-Identifier: AGPL-3.0-only
// Included inside the fixed engine by import_danmu.py. Keep platform-specific metadata,
// permissions, response formats and anonymous request state inside this one JS context.
// Only the public ID and page URL paired in an iQIYI episode row are reusable.
// Drop conflicting mappings. The normal page lookup remains available for other catalogues.
const ctIqiyiIds = new Map();
function ctIqiyiPage(page, id) {
    if (typeof page === "string" && page.length <= 4096 && /^[1-9]\d{0,17}$/.test(id)) {
        const known = ctIqiyiIds.get(page);
        if (known !== undefined && known !== id) ctIqiyiIds.set(page, null);
        else if (ctIqiyiIds.size < 8192) ctIqiyiIds.set(page, id);
    }
    return page;
}

// Use only the catalogue's own explicit playlink_num, joined by the entire URL
// including the query (multiple Youku episodes can share a path). Protocol is
// normalized in exactly the same way as in TvDanmuRuntime.episodeUrl.
let ct360Details = 0;
async function ct360Labels(provider, show, category, keyword) {
    const list = show.seriesPlaylinks;
    const site = show.seriesSite;
    const label = n => /^[1-9]\d{0,4}$/.test(String(n)) ? String(n) : "";
    const key = url => typeof url === "string" && url.length <= 4096 && /^https?:\/\//.test(url)
        ? url.replace(/^http:/, "https:") : "";
    if (!T.vodAllowedPlatforms.includes(site) || String(show.titleTxt).trim() !== String(keyword).trim()
            || !/^[A-Za-z0-9_-]{1,96}$/.test(String(show.en_id || ""))
            || list.length < 2 || list.length > 1000 || ct360Details >= 2
            || !list.some(row => row && !label(row.playlink_num))) return list;
    ct360Details++;
    try {
        const rows = await provider.getEpisodesV1(category, show.en_id, site, list.length);
        const byUrl = new Map();
        const byNumber = new Map();
        for (const row of rows) {
            const url = key(row.url);
            const num = label(row.name);
            if (!url || !num) continue;
            byUrl.set(url, byUrl.has(url) && byUrl.get(url) !== num ? null : num);
            byNumber.set(num, byNumber.has(num) && byNumber.get(num) !== url ? null : url);
        }
        // A detail must agree with explicit labels already present in the short list.
        // Use these only to veto conflicts, never to invent a missing detail.
        for (const row of list) {
            if (!row) continue;
            const url = key(row.url);
            const num = label(row.playlink_num);
            if (!url || !num) continue;
            if (byUrl.has(url) && byUrl.get(url) !== num) byUrl.set(url, null);
            if (byNumber.has(num) && byNumber.get(num) !== url) byNumber.set(num, null);
        }
        return list.map(row => {
            if (!row || row.playlink_num) return row;
            const url = key(typeof row === "string" ? row : row.url);
            const num = byUrl.get(url);
            return num && byNumber.get(num) === url ? {url, playlink_num: num} : row;
        });
    } catch (ignored) {
        return list;
    }
}

function ctMangoId(value) {
    return (typeof value === "string" || Number.isSafeInteger(value)) && /^[1-9]\d{0,17}$/.test(value);
}

// The first page is the current month (cur.m can be "0"). Other months and pages
// belong to the same collection. Keep both halves of an issue, even on the same date.
async function ctMangoCatalogue(cid) {
    if (!ctMangoId(cid)) return [];
    let budget = 12;
    async function fetchPage(month, page) {
        if (--budget < 0) throw Error("Mango catalogue limit");
        const url = "https://pcweb.api.mgtv.com/variety/showlist?allowedRC=1&collection_id=" + cid +
            "&month=" + month + "&page=" + page + "&_support=10000000";
        const response = await $(url, {headers: {Referer: "https://www.mgtv.com/"}});
        const body = typeof response.data === "string" ? JSON.parse(response.data) : response.data;
        const data = body && body.data;
        if (!data || !Array.isArray(data.list) || data.list.length > 1000 ||
                (body.code != null && Number(body.code) !== 200) ||
                (data.cur && data.cur.cid && String(data.cur.cid) !== cid) ||
                (data.pageNo && Number(data.pageNo) !== page)) throw Error("Invalid Mango catalogue");
        return data;
    }
    const first = await fetchPage("", 1);
    const tabs = Array.isArray(first.tab_m) ? first.tab_m : [];
    const current = first.cur && Number(first.cur.m) ? first.cur.m : tabs[0] && tabs[0].m;
    const months = new Set([""]);
    for (const tab of tabs) {
        const month = String(tab && tab.m);
        if (/^(?:19|20)\d{2}(?:0[1-9]|1[0-2])$/.test(month) && month !== String(current)) months.add(month);
    }
    if (months.size > budget + 1) throw Error("Mango month limit");
    const episodes = new Map();
    for (const month of months) {
        let data = month === "" ? first : await fetchPage(month, 1);
        const pages = Number(data.pageSize) > 0 ? Math.ceil(Number(data.total) / data.pageSize) : 1;
        for (let page = 1; ; page++) {
            for (const row of data.list) {
                if (!row || String(row.src_clip_id) !== cid || !ctMangoId(row.video_id)
                        || String(row.isnew) === "2") continue;
                const vid = String(row.video_id);
                if (!episodes.has(vid)) episodes.set(vid, row);
            }
            if (episodes.size > 1000) throw Error("Mango episode limit");
            if (!(page < pages)) break;
            data = await fetchPage(month, page + 1);
        }
    }
    return Array.from(episodes.values());
}

function ctMangoSegments(url, startMs, endMs) {
    const page = /^https:\/\/www\.mgtv\.com\/b\/([1-9]\d{0,17})\/([1-9]\d{0,17})\.html$/.exec(url);
    const segmentList = [];
    if (page && endMs <= 86400000) {
        for (let ms = Math.floor(startMs / 60000) * 60000; ms < endMs; ms += 60000) {
            segmentList.push({type: "imgo", segment_start: ms / 1000, segment_end: ms / 1000 + 60,
                url: "https://galaxy.bz.mgtv.com/rdbarrage?vid=" + page[2] + "&cid=" + page[1] + "&time=" + ms});
        }
    }
    return {segmentList};
}

async function ctMangoItems(part) {
    const response = await $(part.url);
    const body = typeof response.data === "string" ? JSON.parse(response.data) : response.data;
    const data = body && body.data;
    const start = part.segment_start * 1000, end = part.segment_end * 1000;
    if (!data || (body.status != null && String(body.status) !== "0") ||
            (data.next != null && Number(data.next) !== end) ||
            (data.interval != null && Number(data.interval) !== 60)) throw Error("Invalid Mango minute");
    // A valid empty minute is returned as {interval:60,next:...,items:null}.
    if (data.items === null && Number(data.next) === end && Number(data.interval) === 60) return [];
    if (!Array.isArray(data.items)) throw Error("Invalid Mango comments");
    return data.items.filter(row => row && typeof row.content === "string" && row.content.trim() &&
        (Number.isSafeInteger(row.time) || typeof row.time === "string" && /^\d+$/.test(row.time)) &&
        row.time >= start && row.time < end);
}

async function ctPlaybackWindow(params) {
    const {url, startMs, endMs} = params;
    const fail = {success: false, comments: []};
    if (!Number.isSafeInteger(startMs) || !Number.isSafeInteger(endMs) ||
        startMs < 0 || endMs <= startMs || endMs - startMs > 30000) return fail;
    try {
        if (endMs > 86400000) return fail;
        const extra = await ctSupplementWindow(url, startMs, endMs);
        if (extra) return extra;
        const host = new URL(url).hostname;
        const source = host === "www.iqiyi.com" ? yc :
                       host === "www.bilibili.com" ? or :
                       host === "www.mgtv.com" ? bc :
                       host === "v.youku.com" ? gc : null;
        if (!source || url.includes("/combine?") || Nt(url).offset) return fail;
        const tvId = source === yc && typeof params.ctTvId === "string" &&
            /^[1-9]\d{0,17}$/.test(params.ctTvId) ? params.ctTvId : null;
        const manifest = source === bc ? await source.getEpisodeDanmuSegments(url, startMs, endMs)
                              : tvId ? await source.getEpisodeDanmuSegments(url, tvId)
                              : await source.getEpisodeDanmuSegments(url);
        const all = manifest && manifest.segmentList;
        if (!Array.isArray(all) || !all.length || all.length > 2000) return fail;
        // Platform segments are in seconds. The app's windows are half-open millisecond ranges.
        const parts = all.filter(p => p.segment_start * 1000 < endMs &&
            p.segment_end * 1000 > startMs && p.segment_start < p.segment_end);
        if (!parts.length) {
            const last = all[all.length-1];
            return last.segment_end * 1000 <= startMs ? {success: true, comments: []} : fail;
        }
        if (parts.length > 2) return fail;
        const data = await Promise.all(parts.map(async p => {
            const raw = await source.getEpisodeSegmentDanmu(p, {throwOnError: true});
            if (!Array.isArray(raw)) throw Error("Invalid segment");
            const formatted = source.formatComments(raw);
            // Fi rounds to centiseconds. An item at 59999 ms belongs to this minute.
            if (source === bc) return formatted.map(row => ({
                time: row.timepoint, text: row.content, mode: row.ct, color: row.color
            }));
            return Fi(formatted, p.type);
        }));
        return ctTvWindows(data, parts, startMs, endMs);
    } catch (ignored) {
        return fail;
    }
}

// The input is sorted. Reserve a share for each occupied time bucket, then
// redistribute unused capacity to the busiest ones. A quiet scene can otherwise
// lose every comment when the opening credits are dense.
function ctTvSample(comments, limit, span) {
    if (comments.length <= limit) return comments;
    const bucket = row => Math.floor(Math.round(row.time * 1000) / span);
    const offsets = [0];
    for (let i = 1; i < comments.length; i++) {
        if (bucket(comments[i]) !== bucket(comments[i-1])) offsets.push(i);
    }
    offsets.push(comments.length);
    const sizes = offsets.slice(1).map((stop, i) => stop - offsets[i]);
    let spare = limit;
    let busy = sizes.length;
    const ordered = sizes.slice().sort((a, b) => a - b);
    for (const size of ordered) {
        if (size * busy > spare) break;
        spare -= size;
        busy--;
    }
    const cap = Math.floor(spare / busy);
    let extra = spare % busy;
    const sample = [];
    for (let i = 0; i < sizes.length; i++) {
        const size = sizes[i];
        let take = Math.min(size, cap);
        if (size > cap && extra > 0) { take++; extra--; }
        for (let j = 0; j < take; j++) {
            const index = take === 1 ? 0 : Math.floor(j * (size - 1) / (take - 1));
            sample.push(comments[offsets[i] + index]);
        }
    }
    return sample;
}

function ctTvWindows(data, parts, startMs, endMs) {
    const rows = [].concat(...data);
    // A TV may have only a small 32-bit heap. Keep dense segments inside JS,
    // crossing the bridge with at most one 30-second window in that case.
    if (parts.length !== 1 || rows.length > 6000) {
        // Nx is also used for whole episodes and processes at most the first 20k inputs.
        // Normalize in batches so later windows survive and the TV bridge stays bounded.
        let comments = [];
        for (let at = 0; at < rows.length; at += 1024) {
            for (const row of Nx({comments: rows.slice(at, at + 1024)})) {
                const ms = Math.round(row.time * 1000);
                if (ms >= startMs && ms < endMs) comments.push(row);
            }
        }
        comments.sort((a, b) => a.time - b.time);
        comments = ctTvSample(comments, 600, 1000);
        return {success: true, comments};
    }
    const comments = Nx({comments: rows});
    return {success: true, comments,
        rangeStartMs: Math.round(parts[0].segment_start * 1000),
        rangeEndMs: Math.round(parts[0].segment_end * 1000)};
}
