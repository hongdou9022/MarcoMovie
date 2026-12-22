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

async function ctPlaybackWindow(params) {
    const {url, startMs, endMs} = params;
    const fail = {success: false, comments: []};
    if (!Number.isSafeInteger(startMs) || !Number.isSafeInteger(endMs) ||
        startMs < 0 || endMs <= startMs || endMs - startMs > 30000) return fail;
    try {
        const host = new URL(url).hostname;
        const source = host === "www.iqiyi.com" ? yc :
                       host === "www.bilibili.com" ? or :
                       host === "v.youku.com" ? gc : null;
        if (!source || url.includes("/combine?") || Nt(url).offset) return fail;
        const tvId = source === yc && typeof params.ctTvId === "string" &&
            /^[1-9]\d{0,17}$/.test(params.ctTvId) ? params.ctTvId : null;
        const manifest = tvId ? await source.getEpisodeDanmuSegments(url, tvId)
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
            return Fi(source.formatComments(raw), p.type);
        }));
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
            if (comments.length > 600) {
                const last = comments.length - 1;
                const sample = [];
                for (let i = 0; i < 600; i++) sample.push(comments[Math.floor(i * last / 599)]);
                comments = sample;
            }
            return {success: true, comments};
        }
        const comments = Nx({comments: rows});
        return {success: true, comments,
            rangeStartMs: Math.round(parts[0].segment_start * 1000),
            rangeEndMs: Math.round(parts[0].segment_end * 1000)};
    } catch (ignored) {
        return fail;
    }
}
