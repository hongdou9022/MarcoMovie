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

// Both search results and the season API can supply a complete title as well
// as its subtitle. Compare the two fields before combining them. A repeated
// phrase within the subtitle itself is part of the original programme name.
function ctMobileBiliTitle(name, extra) {
    const raw = String(name || "").trim();
    const suffix = String(extra || "").trim();
    const label = /^\d+(\.\d+)?$/.test(raw) ? "第" + raw + "话" : raw;
    if (!suffix || suffix === raw || suffix === label || label.endsWith(" " + suffix)) return label;
    return (label + " " + suffix).trim();
}

function ctMobileMangoId(value) {
    return (typeof value === "string" || Number.isSafeInteger(value)) && /^[1-9]\d{0,17}$/.test(value);
}

// The first page is the newest month. Keep each collection (including special
// editions) separate and keep t2 and t1 together even when dates are repeated.
async function ctMobileMangoCatalogue(cid, movie = false) {
    if (!ctMobileMangoId(cid)) return [];
    async function page(month) {
        const reply = await $("https://pcweb.api.mgtv.com/variety/showlist?allowedRC=1&collection_id=" +
            cid + "&month=" + month + "&page=1&_support=10000000",
            {headers: {Referer: "https://www.mgtv.com/"}});
        const body = reply.data, data = body && body.data;
        if (!data || !Array.isArray(data.list) || (body.code != null && Number(body.code) !== 200) ||
            (data.cur && data.cur.cid && String(data.cur.cid) !== cid)) throw Error("Invalid Mango catalogue");
        return data;
    }
    const first = await page("");
    const tabs = !movie && Array.isArray(first.tab_m) ? first.tab_m : [];
    const months = new Set(tabs.slice(0, 12).map(tab => String(tab && tab.m))
        .filter(month => /^(?:19|20)\d{2}(?:0[1-9]|1[0-2])$/.test(month)));
    if (tabs.length) months.delete(String(tabs[0] && tabs[0].m));
    const rest = await Promise.all(Array.from(months, page));
    const seen = new Set(), rows = [];
    for (const data of [first, ...rest]) {
        for (const row of data.list) {
            if (!row || String(row.src_clip_id) !== cid || !ctMobileMangoId(row.video_id) ||
                String(row.isnew) === "2" || seen.has(String(row.video_id))) continue;
            seen.add(String(row.video_id));
            rows.push(row);
        }
    }
    return rows;
}

// The public feed uses absolute millisecond offsets, one minute per request.
// Construct only the intersecting minute(s), with no full-video or CDN lookup.
function ctMobileMangoParts(url, startMs, endMs) {
    const page = /^https:\/\/www\.mgtv\.com\/b\/([1-9]\d{0,17})\/([1-9]\d{0,17})\.html$/.exec(url);
    if (!page || endMs > 86400000) return [];
    const parts = [];
    for (let ms = Math.floor(startMs / 60000) * 60000; ms < endMs; ms += 60000) {
        parts.push({type: "imgo", segment_start: ms / 1000, segment_end: ms / 1000 + 60,
            url: "https://galaxy.bz.mgtv.com/rdbarrage?vid=" + page[2] + "&cid=" + page[1] + "&time=" + ms});
    }
    return parts;
}

async function ctMobileMangoMinute(part) {
    const reply = await $(part.url);
    const body = reply.data, data = body && body.data;
    const until = part.segment_end * 1000;
    if (!data || (body.status != null && String(body.status) !== "0") ||
        (data.interval != null && Number(data.interval) !== 60) ||
        (data.next != null && Number(data.next) !== until)) throw Error("Invalid Mango segment");
    // A confirmed empty minute has items:null. A missing/malformed response is retryable.
    if (data.items === null && Number(data.interval) === 60 && Number(data.next) === until) return [];
    if (!Array.isArray(data.items)) throw Error("Invalid Mango items");
    return data.items.filter(row => row && typeof row.content === "string" && row.content.trim() &&
        /^\d+$/.test(row.time) && Number(row.time) >= until - 60000 && Number(row.time) < until);
}

// 360's search can contain a full list of episode links without any ordinals.
// Limit the extra work to one exact mobile search result and two detail pages.
// None of these details replace a page URL or participate in a direct provider's preview.
function ctMobileSeries(rows, keyword) {
    const exact = rows.filter(item => item.titleTxt === keyword &&
        (item.cat_name === "动漫" || item.cat_name === "电视剧") &&
        Array.isArray(item.seriesPlaylinks) && item.seriesPlaylinks.length &&
        T.vodAllowedPlatforms.includes(item.seriesSite));
    if (exact.length !== 1) return null;
    const series = exact[0];
    if (!/^[a-zA-Z0-9_-]{1,80}$/.test(series.en_id || "") ||
        !/^[1-9]\d{0,15}$/.test(series.id) || !/^(?:19|20)\d{2}$/.test(series.year) ||
        series.seriesPlaylinks.length > 400) return null;
    return series.seriesPlaylinks.some(row => typeof row === "string" || (row && row.url && !row.playlink_num)) ? series : null;
}

async function ctMobileEpisodeLabels(api, category, series) {
    const original = series.seriesPlaylinks.map(row => typeof row === "string" ? {url: row} : row);
    const site = series.seriesSite;
    let timer;
    try {
        const calls = [];
        for (let start = 1; start <= original.length; start += 200) {
            calls.push(api.get360Detail(category, series.en_id, site, start, Math.min(start + 199, original.length)));
        }
        const pages = await Promise.race([
            Promise.all(calls), new Promise(resolve => {timer = setTimeout(() => resolve(null), 1600);})
        ]);
        if (!pages) return original;
        const urls = new Map(), numbers = new Map(), seen = new Set();
        const key = row => row && typeof row.url === "string" && row.url.length <= 4096 &&
            /^https?:\/\/[^/\s]+\/[^\s]+$/.test(row.url) ? row.url.replace(/^http:/, "https:") : "";
        function record(map, id, value) {
            if (!map.has(id)) map.set(id, value);
            else if (map.get(id) !== value) map.set(id, null);
        }
        function register(row, detail) {
            const url = key(row);
            const n = String(row && row.playlink_num || "");
            const number = /^\d{1,5}$/.test(n) && Number(n) > 0 ? Number(n) : null;
            if (!detail && url) {
                if (seen.has(url)) urls.set(url, null);
                seen.add(url);
            }
            if (url && (detail || n)) record(urls, url, number);
            if (number) record(numbers, number, url);
        }
        for (const row of original) register(row, false);
        for (const page of pages) {
            const info = page && page.data;
            if (!info || String(info.id) !== String(series.id) || info.ent_id !== series.en_id ||
                info.title !== series.titleTxt || String(info.pubdate).split("-")[0] !== String(series.year))
                return original;
            const details = info.allepidetail && info.allepidetail[site];
            if (!Array.isArray(details) || !details.length || details.length > 1500) return original;
            for (const row of details) register(row, true);
        }
        return original.map(row => {
            const url = key(row), n = urls.get(url);
            if (!n || numbers.get(n) !== url || row.playlink_num) return row;
            return {...row, playlink_num: n};
        });
    } catch (ignored) {
        return original;
    } finally {
        if (timer != null) clearTimeout(timer);
    }
}

// The input is sorted. Reserve a share for each occupied time bucket, then
// redistribute unused capacity to the busiest ones. A quiet scene can otherwise
// lose every comment when the opening credits are dense.
function ctMobileSample(comments, limit, span) {
    if (comments.length <= limit) return comments;
    const bucket = row => Math.floor(Math.round(row.time * 1000) / span);
    const groups = [], sample = [];
    for (let start = 0; start < comments.length;) {
        const sec = bucket(comments[start]);
        let stop = start + 1;
        while (stop < comments.length && bucket(comments[stop]) === sec) stop++;
        groups.push({start, size: stop - start});
        start = stop;
    }
    let remaining = limit;
    const bySize = groups.slice().sort((a, b) => a.size - b.size);
    for (let i = 0; i < bySize.length; i++) {
        const group = bySize[i];
        group.take = Math.min(group.size, Math.floor(remaining / (bySize.length - i)));
        remaining -= group.take;
    }
    for (const {start, size, take} of groups) {
        const stride = take > 1 ? (size - 1) / (take - 1) : 0;
        for (let i = 0; i < take; i++) sample.push(comments[start + Math.round(i * stride)]);
    }
    return sample;
}

// Keep a complete segment for neighbouring seeks on mobile. The engine's
// whole-episode normalizer stops at 20,000 inputs. Processing smaller batches
// first keeps that cutoff from dropping all later windows of a busy segment.
function ctMobileWindows(data, parts, startMs, endMs) {
    const span = 30000;
    const limit = 1500; // DanmuSegmentCache.MAX_WINDOW_ITEMS
    const from = Math.round(parts[0].segment_start * 1000);
    const until = Math.round(parts[0].segment_end * 1000);
    const complete = parts.length === 1 && from >= 0 && from <= startMs && until >= endMs
        && until - from <= 12 * span && from % span === 0 && until <= 86400000;
    const begin = complete ? from : startMs;
    const end = complete ? until : endMs;
    const windows = Array.from({length: Math.ceil((end - begin) / span)}, () => []);
    for (const rows of data) {
        for (let first = 0; first < rows.length; first += 4096) {
            const batch = Nx({comments: rows.slice(first, first + 4096)});
            for (const row of batch) {
                const ms = Math.round(row.time * 1000);
                if (ms >= begin && ms < end) windows[Math.floor((ms - begin) / span)].push(row);
            }
        }
    }
    const comments = [];
    for (const window of windows) {
        if (window.length <= limit) {
            for (const item of window) comments.push(item);
            continue;
        }
        window.sort((a, b) => a.time - b.time);
        for (const item of ctMobileSample(window, limit, 1000)) comments.push(item);
    }
    // At most 12 x 1,500 comments cross the bridge. An unaligned or split
    // window cannot promise adjacent coverage to the Java cache.
    return complete ? {success: true, comments, rangeStartMs: from, rangeEndMs: until}
                    : {success: true, comments};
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
        const manifest = source === bc ? {segmentList: ctMobileMangoParts(url, startMs, endMs)}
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
            const raw = source === bc ? await ctMobileMangoMinute(p)
                                     : await source.getEpisodeSegmentDanmu(p, {throwOnError: true});
            if (!Array.isArray(raw)) throw Error("Invalid segment");
            return Fi(source.formatComments(raw), p.type, 3);
        }));
        return ctMobileWindows(data, parts, startMs, endMs);
    } catch (ignored) {
        return fail;
    }
}
