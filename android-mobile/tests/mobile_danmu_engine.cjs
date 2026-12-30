// SPDX-License-Identifier: GPL-3.0-only
// Offline engine fixture. No real application data, fetch, storage or module loader in the VM.
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const asset = path.join(__dirname, "../src/main/assets/local_danmaku/engine.js");
const runtime = path.join(__dirname, "../src/main/java/com/cloud/movie/MobileDanmuScript.java");
const script = fs.readFileSync(asset);
const digest = crypto.createHash("sha256").update(script).digest("hex");
const pin = fs.readFileSync(runtime, "utf8").match(/\bSHA256\s*=\s*"([a-f0-9]{64})"\s*;/);
assert.equal(pin?.[1], digest, "Java digest must match the packaged danmu engine");

const keyword = "云端列车";
const requests = new Set();
const waits = new Map();
const groups = [];
let searches = 0;
let details = 0;
let slowSource;
let context = vm.createContext({
    __ctSearchMs: 450,
    DanmakuHost: {
        group(json) {
            groups.push(JSON.parse(json));
            if (slowSource) slowSource();
        },
        request(id, url, options) {
            const host = new URL(url).hostname;
            requests.add(host);
            let data;
            if (url.includes("/MbSearch?")) {
                searches++;
                assert.equal(JSON.parse(JSON.parse(options).body).query, keyword);
                data = {ret: 0, data: {normalList: {itemList: [{
                    doc: {id: "tvfixture"},
                    videoInfo: {title: keyword, year: 2024, typeName: "电视剧",
                        subjectDoc: {videoNum: 2}, playSites: [{enName: "qq"}]}
                }, {
                    doc: {id: "secondfixture"},
                    videoInfo: {title: keyword, year: 2021, typeName: "电视剧",
                        subjectDoc: {videoNum: 2}, playSites: [{enName: "qq"}]}
                }]}}};
            } else if (url.includes("/GetPageData?")) {
                details++;
                const item_datas = [
                    {item_params: {vid: "v0123456789", play_title: "第12集"}},
                    {item_params: {vid: "a0123456789"}},
                ];
                data = {ret: 0, data: {module_list_datas: [{
                    module_datas: [{item_data_lists: {item_datas}}]
                }]}};
            } else if (host === "api.so.360kan.com") {
                // This source only responds after the Tencent group is published.
                const rows = [{titleTxt: keyword, cat_name: "电视剧", id: "41235",
                    year: 2024, seriesSite: "qq", seriesPlaylinks: [
                        {playlink_num: "12", url: "https://v.qq.com/x/cover/other/u0123456789.html"}
                    ]}];
                slowSource = () => setImmediate(() => context.__dmHttpComplete(id, JSON.stringify({
                    status: 200, headers: {"content-type": "application/json"},
                    bodyText: JSON.stringify({data: {longData: {rows}}})
                })));
                if (!context.DanmakuHost.group) slowSource();
                return;
            } else if (url === "https://v.qq.com/x/cover/tvfixture/v0123456789.html") {
                data = "<title>云端列车</title>";
            } else if (url.endsWith("/barrage/base/v0123456789")) {
                data = {segment_index: {"0": {segment_start: "0", segment_name: "0/60000"}}};
            } else if (url.endsWith("/barrage/segment/v0123456789/0/60000")) {
                data = {barrage_list: [{time_offset: "30500", content: "受控样本", up_count: 0,
                    content_style: JSON.stringify({position: 2, color: "#00FF00"})}]};
            } else {
                return; // A stalled unrelated origin must not suppress successful providers.
            }
            setImmediate(() => context.__dmHttpComplete(id, JSON.stringify({
                status: 200, headers: {"content-type": typeof data === "string" ? "text/html" : "application/json"},
                bodyText: typeof data === "string" ? data : JSON.stringify(data)
            })));
        },
        timer(id, ms) {
            waits.set(id, setTimeout(() => context.__dmTimerFire(id), ms));
        },
        clearTimer(id) {clearTimeout(waits.get(id));},
        abort() {},
        log() {},
        randomBytes(n) {return Buffer.alloc(n).toString("base64");},
    }
}, {codeGeneration: {strings: false, wasm: false}});

function varint(value) {
    const bytes = [];
    while (value > 127) {
        bytes.push((value & 127) | 128);
        value >>>= 7;
    }
    return [...bytes, value];
}

// The mobile catalogue keeps its original order. Only an independently confirmed
// URL can add a missing episode number. Response positions may vary across pages.
async function mobileCatalogue() {
    const link = n => "https://v.qq.com/x/cover/list/v" + String(n).padStart(10, "0") + ".html";
    const entry = (n, value) => ({url: link(n), playlink_num: value});
    const brief = [entry(4, 4), entry(2), entry(1), entry(3), entry(7)];
    const valid = [entry(1, "1"), entry(2, "2"), entry(3, 3), entry(4, "04"), entry(7, 7)];
    async function run(list, page, changes = {}, expected = [[1, list.length]]) {
        const lookups = [];
        const local = vm.createContext({__ctSearchMs: 1100, DanmakuHost: {
            request(id, url) {
                const u = new URL(url);
                const record = {titleTxt: keyword, cat_name: "动漫", id: "12456", en_id: "series001",
                    year: 2024, seriesSite: "qq", seriesPlaylinks: list};
                let data = {};
                if (u.hostname === "api.so.360kan.com" && u.pathname === "/index") {
                    data = {longData: {rows: [record]}};
                } else if (u.hostname === "api.web.360kan.com" && u.pathname === "/v1/detail") {
                    const p = u.searchParams, start = Number(p.get("start")), end = Number(p.get("end"));
                    lookups.push([start, end, p.get("cat"), p.get("id"), p.get("site")]);
                    data = page && {id: 12456, ent_id: "series001", title: keyword, pubdate: "2024-01-01",
                        allepidetail: {qq: page.slice(start - 1, end)}, ...changes};
                }
                setImmediate(() => local.__dmHttpComplete(id, JSON.stringify({status: 200,
                    headers: {"content-type": "application/json"}, bodyText: JSON.stringify({code: 0, data})})));
            },
            timer(id, ms) {waits.set(id, setTimeout(() => local.__dmTimerFire(id), ms));},
            clearTimer(id) {clearTimeout(waits.get(id));},
            abort() {}, log() {}, randomBytes(n) {return Buffer.alloc(n).toString("base64");}
        }}, {codeGeneration: {strings: false, wasm: false}});
        vm.runInContext(script.toString("utf8"), local, {timeout: 2000, filename: "engine.js"});
        const result = await local.OmniDanmakuEngine.search({keyword});
        const show = result.animes.find(row => row.source === "360");
        assert.ok(show);
        assert.deepEqual(lookups, expected.map(pair => [...pair, "4", "series001", "qq"]));
        return Array.from(show.__episodes, e => e.episodeTitle.replace(/^【[^】]+】\s*/, ""));
    }
    const unknown = "未标集号";
    const plain = ["第4集", unknown, unknown, unknown, unknown];
    const reordered = [...valid];
    reordered[0] = {...valid[0], url: link(1).replace("https:", "http:")};
    assert.deepEqual(await run(brief, reordered), ["第4集", "第2集", "第1集", "第3集", "第7集"]);
    assert.deepEqual(await run(brief, null), plain);
    assert.deepEqual(await run([link(2), link(1)], valid), ["第2集", "第1集"]);
    assert.deepEqual(await run([entry(2), entry(2), entry(1)], valid),
        [unknown, unknown, "第1集"]);
    assert.deepEqual(await run([entry(1), entry(3), link(12)], [entry(1, 1), entry(3, 3)]),
        ["第1集", "第3集", unknown]);
    for (const bad of [{ent_id: "other"}, {id: "111"}, {title: keyword + "第二季"}, {pubdate: "2023"}]) {
        assert.deepEqual(await run(brief, valid, bad), plain);
    }
    assert.deepEqual(await run(brief, [entry(1, 2), entry(2, 2), entry(3, 4), entry(4, 5),
        {...entry(7, 7), url: link(7) + "?edition=other"}]), plain);
    assert.deepEqual(await run([entry(4, 4), entry(2), entry(1), entry(3)],
        [entry(1, 1), entry(1, 2), entry(2, 2), entry(3, 4)]), ["第4集", unknown, unknown, unknown]);
    assert.deepEqual(await run([entry(1, 1),entry(2, 2)], null, {}, []), ["第1集", "第2集"]);
    const large = Array.from({length: 263}, (_, i) => entry(i + 1, i + 1));
    const labels = await run(large.map(r => ({url: r.url})).reverse(), large, {}, [[1, 200], [201, 263]]);
    assert.equal(labels.length, 263);
    assert.equal(labels[0], "第263集");
    assert.equal(labels[262], "第1集");
}

async function mobileCaptions() {
    const local = vm.createContext({__ctSearchMs: 650, DanmakuHost: {
        request(id, url) {
            const u = new URL(url);
            const data = u.hostname === "api.bilibili.com" && u.pathname.endsWith("/search/type")
                    && u.searchParams.get("search_type") === "media_bangumi" ? {result: [{
                title: keyword, season_id: 773, pubdate: "2024", season_type_name: "国创", ep_size: 3,
                eps: [{id: 51, title: "第1话 星空", long_title: "星空"},
                      {id: 52, title: "2", long_title: "繁星 繁星"},
                      {id: 53, title: "3", long_title: "3"}]
            }]} : {};
            setImmediate(() => local.__dmHttpComplete(id, JSON.stringify({status: 200,
                headers: {"content-type": "application/json"}, bodyText: JSON.stringify({code: 0, data})})));
        },
        timer(id, ms) {waits.set(id, setTimeout(() => local.__dmTimerFire(id), ms));},
        clearTimer(id) {clearTimeout(waits.get(id));},
        abort() {}, log() {}, randomBytes(n) {return Buffer.alloc(n).toString("base64");}
    }}, {codeGeneration: {strings: false, wasm: false}});
    vm.runInContext(script.toString("utf8"), local, {timeout: 2000, filename: "engine.js"});
    const result = await local.OmniDanmakuEngine.search({keyword});
    const show = result.animes.find(row => row.source === "bilibili");
    assert.ok(show);
    assert.deepEqual(Array.from(show.__episodes, e => e.episodeTitle.replace(/^【[^】]+】\s*/, "")),
        ["第1话 星空", "第2话 繁星 繁星", "第3话"]);
}

async function mobileMango() {
    const requests = [], groups = [];
    const show = {clipId: 321, title: keyword, source: "", desc: ["类型: 综艺 / 2026"]};
    const item = (id, date, title) => ({src_clip_id: "321", video_id: id, t2: date, t1: title});
    const current = item(50, "2026-11-05", "第4期上：翻篇");
    const prior = [item(40, "2026-10-29", "第3期下：乙"), item(30, "2026-10-29", "第3期上：甲"),
        item(21, "2026-10-22", "抢鲜版 第2期"), item(22, "2026-10-22", "第2期 加更版"),
        item(20, "2026-10-22", "第2期"), item(10, "2026-10-22", "第1期"),
        {...current, video_id: "50"}, {...current, video_id: 51, isnew: 2},
        {...current, video_id: 52, src_clip_id: 654}, {...current, video_id: "1&vid=2"}];
    let minute;
    const local = vm.createContext({__ctSearchMs: 1100, DanmakuHost: {
        group(json) {groups.push(JSON.parse(json));},
        request(id, url) {
            const u = new URL(url);
            const key = u.hostname + u.pathname;
            const args = u.searchParams;
            let body = {code: 0, data: {}};
            if (u.hostname.endsWith(".mgtv.com")) requests.push(u);
            if (key === "mobileso.bz.mgtv.com/aphone/search/rebirth/v2") {
                body = {code: 200, data: {contents: [
                    {type: "mediaRebirthV2", data: [show, {...show, clipId: "321"},
                        {...show, clipId: "321&month=x"}, {...show, source: "other", clipId: 123}]},
                    {type: "mediaRebirthV3", data: [{...show, clipId: "654", title: keyword + " 沉浸版"}]}
                ]}};
            } else if (key === "pcweb.api.mgtv.com/variety/showlist") {
                const clip = args.get("collection_id");
                const list = clip === "654" ? [{...current, src_clip_id: 654, video_id: "60"}]
                    : args.get("month") === "" ? [current] : prior;
                const tab_m = clip === "654" ? [] : ["202611", "202610", "202610", "202613",
                    "202609&collection_id=654"].map(m => ({m}));
                body = {code: 200, data: {cur: {cid: clip}, list, tab_m}};
            } else if (key === "galaxy.bz.mgtv.com/rdbarrage") {
                body = minute(Number(args.get("time")));
            }
            setImmediate(() => local.__dmHttpComplete(id, JSON.stringify({status: 200,
                headers: {"content-type": "application/json"}, bodyText: JSON.stringify(body)})));
        },
        timer(id, ms) {waits.set(id, setTimeout(() => local.__dmTimerFire(id), ms));},
        clearTimer(id) {clearTimeout(waits.get(id));},
        abort() {}, log() {}, randomBytes(n) {return Buffer.alloc(n).toString("base64");}
    }}, {codeGeneration: {strings: false, wasm: false}});
    vm.runInContext(script.toString("utf8"), local, {timeout: 2000, filename: "engine.js"});
    const engine = local.OmniDanmakuEngine;
    const result = await engine.search({keyword});
    assert.equal(requests.length, 4);
    assert.ok(requests.every(u => u.protocol === "https:"));
    assert.equal(requests[0].searchParams.get("q"), keyword);
    assert.equal(requests[0].searchParams.get("userId"), "0");
    assert.equal(requests[0].searchParams.get("ticket"), "");
    assert.equal(groups.length, 1);
    assert.equal(groups[0].animes.length, 2);
    const mango = result.animes.filter(row => row.source === "imgo");
    assert.deepEqual(groups[0].animes, JSON.parse(JSON.stringify(mango)));
    const episodes = mango.find(row => row.bangumiId === "321").__episodes;
    const other = mango.find(row => row.bangumiId === "654");
    assert.ok(other.animeTitle.includes("沉浸版"));
    assert.deepEqual(Array.from(other.__episodes, row => row.url), ["https://www.mgtv.com/b/654/60.html"]);
    assert.deepEqual(Array.from(episodes, row => row.episodeTitle), [
        "【imgo】 2026-10-22 第1期", "【imgo】 2026-10-22 第2期",
        "【imgo】 2026-10-29 第3期上：甲", "【imgo】 2026-10-29 第3期下：乙",
        "【imgo】 2026-11-05 第4期上：翻篇"
    ]);
    assert.deepEqual(Array.from(episodes, row => row.url),
        [10, 20, 30, 40, 50].map(id => "https://www.mgtv.com/b/321/" + id + ".html"));

    requests.length = 0;
    const url = episodes[2].url;
    const window = (startMs, page = url) => engine.window({url: page, startMs, endMs: startMs + 30000});
    for (const bad of [url + "?v=1", url + "#1", url.replace("https:", "http:"),
        url.replace("321", "000"), url.replace("/b/", "/video/")]) {
        assert.equal((await window(0, bad)).success, false);
    }
    assert.equal(requests.length, 0);
    minute = ms => ({status: 0, data: {interval: 60, next: ms + 60000, items: [
        null, {time: "bad", content: "invalid"}, {time: ms + 60000, content: "outside"},
        {time: ms, content: "start", v2_position: 1}, {time: String(ms + 59999), content: "end"}
    ]}});
    const one = await window(90000);
    assert.equal(one.success, true);
    assert.equal(one.rangeStartMs, 60000);
    assert.equal(one.rangeEndMs, 120000);
    assert.deepEqual(Array.from(one.comments, c => [c.time, c.mode]), [[60, 2], [119.999, 0]]);
    assert.deepEqual(requests.map(u => u.hostname + u.pathname + u.search),
        ["galaxy.bz.mgtv.com/rdbarrage?vid=30&cid=321&time=60000"]);
    requests.length = 0;
    const split = await window(45000);
    assert.ok(split.success && !("rangeStartMs" in split));
    assert.deepEqual(Array.from(split.comments, c => c.time), [59.999, 60]);
    assert.deepEqual(requests.map(u => u.searchParams.get("time")), ["0", "60000"]);
    minute = ms => ({status: 0, data: {interval: 60, next: ms + 60000, items: null}});
    const empty = await window(30000);
    assert.ok(empty.success && !empty.comments.length);
    for (const broken of [{status: 1, data: {items: []}}, {status: 0, data: {}},
        {status: 0, data: {next: 120000, interval: 60, items: null}}]) {
        minute = () => broken;
        assert.equal((await window(0)).success, false);
    }
}

async function nativeWindow() {
    const text = Buffer.from("离线分片");
    const row = [16, ...varint(360250), 24, 1, 40, ...varint(0xffffff), 58, text.length, ...text];
    let binary = Buffer.from([10, ...varint(row.length), ...row]).toString("base64");
    const requested = [];
    let split;
    context.DanmakuHost.request = (id, url) => {
        const target = new URL(url);
        requested.push(target);
        let response;
        if (target.pathname === "/x/web-interface/view") {
            response = {status: 200, headers: {"content-type": "application/json"},
                bodyText: JSON.stringify({code: 0, data: {pages: [{cid: 12345, duration: 720}]}})};
        } else if (target.pathname === "/x/v2/dm/web/seg.so") {
            response = {status: 200, headers: {"content-type": "application/octet-stream"},
                bodyBase64: split ? split[Number(target.searchParams.get("segment_index"))] : binary};
        } else throw Error("Unexpected request");
        setImmediate(() => context.__dmHttpComplete(id, JSON.stringify(response)));
    };
    const url = "https://www.bilibili.com/video/BV1234567890";
    const native = context.OmniDanmakuEngine.window;
    for (const bad of [{url, startMs: -1, endMs: 100}, {url, startMs: 0, endMs: 30001},
            {url, startMs: 0, endMs: 0}, {url: "https://www.bilibili.com/combine?cid=123",
                startMs: 0, endMs: 30000}]) {
        assert.equal((await native(bad)).success, false);
    }
    assert.equal(requested.length, 0);
    const result = await native({url, startMs: 390000, endMs: 420000});
    assert.equal(result.success, true);
    assert.equal(result.rangeStartMs, 360000);
    assert.equal(result.rangeEndMs, 720000);
    assert.equal(requested.length, 2);
    assert.equal(requested[1].searchParams.get("oid"), "12345");
    assert.equal(requested[1].searchParams.get("segment_index"), "2");
    assert.equal(result.comments.length, 1);
    assert.equal(result.comments[0].time, 360.25);
    assert.equal(result.comments[0].text, text.toString());
    const past = await native({url, startMs: 720000, endMs: 750000});
    assert.equal(past.success, true);
    assert.equal(past.comments.length, 0);
    assert.equal(requested.filter(u => u.pathname.endsWith("/seg.so")).length, 1);

    // A single six-minute response spans twelve windows. Deliberately put the
    // late marker after Nx's 20k input limit, with some timestamps out of order.
    const dense = [];
    const encode = (ms, content) => {
        const body = Buffer.from(content);
        const message = [16, ...varint(ms), 24, 1, 40, ...varint(0xffffff), 58, ...varint(body.length), ...body];
        return Buffer.from([10, ...varint(message.length), ...message]);
    };
    for (let i = 0; i < 20000; i++) {
        dense.push(encode(360000 + (19999 - i) * 15, "r" + i));
    }
    dense.push(encode(719999, "尾条"));
    binary = Buffer.concat(dense).toString("base64");
    const last = await native({url, startMs: 690000, endMs: 720000});
    assert.equal(last.success, true);
    assert.ok(last.comments.some(c => c.text === "尾条" && c.time === 719.999),
        "The last window must survive the 20,000 row input cutoff");
    assert.equal(last.rangeStartMs, 360000);
    assert.equal(last.rangeEndMs, 720000);
    assert.ok(last.comments.length <= 18000);
    assert.equal(last.comments.filter(c => c.time >= 660 && c.time < 690).length, 0);
    for (let w = 0; w < 10; w++) {
        const start = 360000 + w * 30000;
        const rows = last.comments.filter(c => Math.floor(Math.round(c.time * 1000) / 30000) === w + 12);
        assert.equal(rows.length, 1500);
        assert.equal(Math.round(rows[0].time * 1000), start);
        assert.equal(Math.round(rows[1499].time * 1000), start + 29985);
        assert.ok(rows.every((row, index) => !index || rows[index - 1].time < row.time));
    }
    // Very crowded single windows still show both ends and don't absorb the next boundary.
    const one = [];
    for (let i = 0; i < 21000; i++) one.push(encode(690000 + i, String(i)));
    one.push(encode(720000, "不属于当前片"));
    binary = Buffer.concat(one).toString("base64");
    const crowded = await native({url, startMs: 690000, endMs: 720000});
    assert.equal(crowded.comments.length, 1500);
    assert.equal(crowded.comments[0].text, "0");
    assert.equal(crowded.comments[1499].text, "20999");

    // A burst must not remove whole seconds of the quieter half of the window.
    const uneven = [];
    for (let i = 0; i < 6000; i++) uneven.push(encode(690000 + i * 2, "dense" + i));
    for (let i = 0; i < 15; i++) uneven.push(encode(705000 + i * 1000, "sparse" + i));
    binary = Buffer.concat(uneven.reverse()).toString("base64");
    const sampled = await native({url, startMs: 690000, endMs: 720000});
    assert.equal(sampled.comments.length, 1500);
    assert.equal(sampled.comments.filter(row => row.text.startsWith("sparse")).length, 15);
    assert.equal(sampled.comments[0].text, "dense0");
    assert.equal(sampled.comments[1499].text, "sparse14");
    assert.ok(sampled.comments.every((row, n, list) => !n || row.time > list[n - 1].time));

    // Straddle a real segment edge. Keep [start, end) and do not cache the two
    // partial responses as if we had returned every other 30-second window.
    split = {
        1: Buffer.concat([encode(344999, "before"), encode(345000, "start"),
            encode(359999, "left")]).toString("base64"),
        2: Buffer.concat([encode(360000, "right"), encode(374999, "last"),
            encode(375000, "end")]).toString("base64")
    };
    const both = await native({url, startMs: 345000, endMs: 375000});
    assert.equal(both.success, true);
    assert.ok(!("rangeStartMs" in both || "rangeEndMs" in both));
    assert.deepEqual(Array.from(both.comments, c => c.text), ["start", "left", "right", "last"]);
}

async function iqiyiWindow() {
    const requested = [];
    const xml = "<i><content>单片</content><showTime>62</showTime><color>ffffff</color></i>";
    const binary = require("node:zlib").brotliCompressSync(Buffer.from(xml)).toString("base64");
    context.DanmakuHost.request = (id, url) => {
        const target = new URL(url);
        requested.push(target);
        const response = {status: 200, headers: {"content-type": "application/json"}};
        if (target.hostname === "pcw-api.iq.com") {
            response.bodyText = JSON.stringify({data: "123456"});
        } else if (target.hostname === "pcw-api.iqiyi.com") {
            const disabled = target.pathname.endsWith("/98765");
            const durationSec = target.pathname.endsWith("/99999") ? 0 : 180;
            response.bodyText = JSON.stringify({data: {durationSec, displayBarrage: !disabled}});
        } else if (target.hostname === "cmts.iqiyi.com") {
            response.headers["content-type"] = "application/octet-stream";
            response.bodyBase64 = binary;
        } else throw Error("Unexpected request");
        setImmediate(() => context.__dmHttpComplete(id, JSON.stringify(response)));
    };
    const get = ctTvId => context.OmniDanmakuEngine.window({
        url: "https://www.iqiyi.com/v_fixture.html", startMs: 60000, endMs: 90000, ctTvId
    });
    const reply = await get("123456");
    assert.equal(reply.success, true);
    assert.equal(requested.length, 2);
    assert.ok(requested[0].pathname.endsWith("/123456"));
    assert.ok(requested[1].pathname.includes("123456_60_2_"));
    assert.equal(reply.rangeStartMs, 60000);
    assert.equal(reply.rangeEndMs, 120000);
    assert.equal(reply.comments[0].time, 62);
    assert.equal(reply.comments[0].text, "单片");
    requested.length = 0;
    assert.equal((await get("98765")).success, false);
    assert.equal(requested.length, 1);
    for (const id of [undefined, "../1234", "99999"]) {
        requested.length = 0;
        assert.equal((await get(id)).success, true);
        assert.ok(requested.some(u => u.pathname === "/api/decode/fixture"));
        assert.equal(requested.filter(u => u.hostname === "cmts.iqiyi.com").length, 1);
    }
}

// Only the transport is synthetic. Exercise the packaged search and window entry points
// with the same URL validation, batching, clock conversion and catalogue snapshots.
async function supplemental() {
    const calls = [], ready = [];
    const endpoint = "https://m.douban.com/rexxar/api/v2/";
    const feed = "https://webapi.miguvideo.com/gateway/live_barrage/videox/barrage/v2/list/111/222";
    const sohu = "https://tv.sohu.com/item/23.html?vid=32";
    const hanju = "https://hxqapi.hiyun.tv/api/danmu/playItem/list?pid=p1&eid=e1";
    const rr = "https://static-dm.qwdjapp.com/v1/produce/danmu/EPISODE/45";
    const le = "https://www.le.com/ptv/vplay/56.html";
    let bad = false, documents = 0, dense = false;
    const local = vm.createContext({__ctSearchMs: 220, DanmakuHost: {
        request(id, url) {
            calls.push(url);
            const u = new URL(url);
            let body = {}, status = 200;
            if (url.startsWith(endpoint + "search?")) {
                body = {subjects: {items: [{type_name: "电视剧", layout: "subject",
                    target_id: "123", target: {title: keyword}}]}};
            } else if (url.startsWith(endpoint + "tv/123?")) {
                body = {id: 123, title: keyword, year: 2026, vendors: [
                    {id: "miguvideo", uri: "app://id?payload=" + encodeURIComponent('{"contentID":"111"}')},
                    {id: "qq", uri: "https://other.invalid/?cid=../unauthorized"},
                    {id: "other", uri: "https://other.invalid/"}]};
            } else if (u.host === "v3-sc.miguvideo.com" && u.pathname.endsWith("/111/1")) {
                body = {body: {data: {epsID: 111, name: keyword, year: 2026, datas: [
                    {name: "第3集", pID: 333}, {name: "第2集", pID: 88, isPrevue: 1},
                    {pID: 400}, {pID: 222, name: "第1集"}, {name: "第5集", pID: "../99"},
                    {pID: 3333, name: "1022第1期：初见"}]}}};
            } else if (url.startsWith(feed + "/")) {
                const start = Number(u.pathname.split("/").at(-3));
                body = {body: {result: [null, {msg: "片头", playtime: start, textcolor: "BADCFE"},
                    {msg: "边界", playtime: start + 30}, {msg: "无时间"}, {msg: " ", playtime: start + 1}]}};
            } else if (u.host === "pl.hd.sohu.com") {
                body = {albumName: keyword, videos: [{vid: "32", video_name: "第1集"}, {vid: "33"}]};
            } else if (u.host === "api.danmu.tv.sohu.com") {
                body = {status: 1, info: {vid: bad ? 99 : 32, comments: [null,
                    {v: "29.999", c: "第一段", t: {p: 4, c: "16711680"}},
                    {v: 30, c: "第二段", t: {p: 5, c: "255"}}, {v: 60, c: "下分钟"}]}};
            } else if (u.host === "hd-my.le.com") {
                const cb = bad ? "untrusted" : u.searchParams.get("callback");
                body = cb + '(' + JSON.stringify({code: 200, data: {list: [null,
                    {txt: "片尾", position: 1, start: 299.5, color: "FF0011"}]}}) + ');';
            } else if (u.host === "d-api-m.le.com") {
                const n = Number(u.searchParams.get("page"));
                body = {code: 200, data: {current_page: n, page_size: 50, total: 76,
                    list: [{pid: 56, vid: 55 + n, episode: n === 1 ? 1 : 76, isyugao: 0,
                        video_type: {"180001": "正片"}}, {pid: 77, vid: 999, episode: 2, isyugao: 0,
                        video_type: {"180001": "正片"}}]}};
            } else if (url === rr) {
                documents++;
                body = [{p: "60.5,4,25,255", d: "尾"}, {p: "2,1,25,16711680", d: "头"}];
                if (dense) {
                    body = Array(17000).fill({p: "16000,1,25,255", d: "片尾"});
                    body.push({p: "301,5,25,255", d: "安静片段"});
                    body.push(...Array(10000).fill({p: "0,1,25,255", d: "片头"}));
                }
            } else if (u.host === "hxqapi.hiyun.tv" && u.searchParams.get("pid") === "p1") {
                body = {danmus: [{t: null, con: "缺少时间"}, {t: 1200, con: "同一条"}, {t: 1200, con: "同一条"}]};
            } else {
                status = 404;
            }
            const reply = {status, headers: {"content-type": typeof body === "string" ? "text/plain" : "application/json"},
                bodyText: typeof body === "string" ? body : JSON.stringify(body)};
            setImmediate(() => local.__dmHttpComplete(id, JSON.stringify(reply)));
        },
        group(json) {ready.push(JSON.parse(json));},
        timer(id, ms) {waits.set(id, setTimeout(() => local.__dmTimerFire(id), ms));},
        clearTimer(id) {clearTimeout(waits.get(id));},
        abort() {}, log() {}, randomBytes(n) {return Buffer.alloc(n, 7).toString("base64");}
    }}, {codeGeneration: {strings: false, wasm: false}});
    // Fixture catalogue inputs. The private adapters are replaced in this VM only.
    const setup = [
        'globalThis.__fixture=()=>{',
        'for(const key of ["renren","migu","aiyifan","hanjutv"]){',
        '  const p=dc(key).instance; p.search=async()=>[]; p.performWinSearch=async()=>[];',
        '}',
        'for(const key of ["leshi","sohu"])dc(key).instance.search=async q=>[{title:q,mediaId:key==="leshi"?56:23,year:2026}];',
        'dc("hanjutv").instance.tvGet=async()=>({bulletchats:[{t:1200,con:"同一条"},{t:1500,con:"互补",tp:2}]});',
        '};var Ox={'
    ].join("\n");
    vm.runInContext(script.toString("utf8").replace("var Ox={", setup), local,
        {timeout: 2000, filename: "engine.js"});
    const engine = local.OmniDanmakuEngine;
    await engine.info({});
    local.__fixture();
    const result = await engine.search({keyword, ctSupplement: true});
    assert.equal(result.success, true);
    const byKey = Object.fromEntries(result.animes.map(a => [a.source, a.__episodes]));
    assert.deepEqual(Object.keys(byKey).sort(), ["leshi", "migu", "sohu"]);
    assert.deepEqual(Array.from(byKey.migu, r => r.episodeTitle), ["第3集", "第1集", "1022第1期：初见"]);
    assert.equal(byKey.migu[1].url, feed);
    assert.deepEqual(Array.from(byKey.sohu, r => r.url), [sohu]);
    assert.deepEqual(Array.from(byKey.leshi, r => r.episodeTitle), ["第1集", "第76集"]);
    assert.equal(byKey.leshi[0].url, le);
    assert.equal(ready.length, 2);
    assert.ok(ready.every(g => g.animes.length === 1 && g.animes[0].animeId));
    assert.ok(!calls.some(url => url.includes("other.invalid")));
    const window = (url, startMs = 0) => engine.window({url, startMs, endMs: startMs + 30000});
    const group = await window(sohu);
    assert.equal(group.rangeEndMs, 60000);
    assert.deepEqual(Array.from(group.comments, c => [c.time, c.mode, c.color]),
        [[29.999, 2, "#FF0000"], [30, 1, "#0000FF"]]);
    assert.deepEqual(Array.from((await window(feed, 20000)).comments, c => [c.time, c.color]),
        [[30, "#BADCFE"]]);
    const long = await window(le, 270000);
    assert.equal(long.comments[0].time, 299.5);
    assert.equal(long.rangeEndMs, 300000);
    const file = await window(rr);
    assert.equal(file.completeEpisode, true);
    assert.deepEqual(Array.from(file.comments, c => [c.time, c.mode]), [[2, 0], [60.5, 1]]);
    assert.equal(documents, 1);
    dense = true;
    const crowded = await window(rr, 300000);
    assert.equal(crowded.comments.length, 12000);
    assert.equal(crowded.comments[0].time, 0);
    assert.equal(crowded.comments.at(-1).time, 16000);
    assert.equal(crowded.comments.filter(r => r.time === 301 && r.text === "安静片段").length, 1);
    const combined = await window(hanju);
    assert.deepEqual(Array.from(combined.comments, c => c.text), ["同一条", "同一条", "互补"]);
    bad = true;
    for (const denied of [le, sohu]) assert.equal((await window(denied)).success, false);
    const before = calls.length;
    for (const addr of [le, sohu, feed, rr, hanju]) {
        for (const broken of [addr + "#bad", addr + "&uri=other", addr.replace("https:", "http:")])
            assert.equal((await window(broken)).success, false);
    }
    assert.equal(calls.length, before);
}

async function check() {
    vm.runInContext(script.toString("utf8"), context, {timeout: 2000, filename: "engine.js"});
    const result = await context.OmniDanmakuEngine.search({keyword});
    assert.equal(result.success, true);
    assert.equal(searches, 1);
    assert.equal(details, 2);
    assert.equal(groups.length, 1);
    assert.equal(groups[0].success, true);
    assert.equal(groups[0].animes.length, 2);
    assert.deepEqual(groups[0].animes, JSON.parse(JSON.stringify(
        result.animes.filter(row => row.source === "tencent"))));
    assert.ok(result.animes.some(row => row.source === "360"));
    const tencent = result.animes.find(row => row.source === "tencent");
    assert.ok(tencent);
    const episodes = tencent.__episodes;
    assert.equal(episodes.length, 2);
    assert.match(episodes[0].episodeTitle, /第12集/);
    assert.match(episodes[1].episodeTitle, /未标集号/);
    assert.ok(!("episodeNumber" in episodes[1]));
    assert.equal(episodes[0].url, "https://v.qq.com/x/cover/tvfixture/v0123456789.html");
    assert.ok(requests.has("pbaccess.video.qq.com"));
    for (const domain of ["youku.com", "iqiyi.com", "bilibili.com", "360kan.com", "mgtv.com"]) {
        assert.ok([...requests].some(host => host.endsWith("." + domain)), domain);
    }
    const full = await context.OmniDanmakuEngine.comments({url: episodes[0].url});
    assert.equal(full.success, true);
    assert.equal(full.comments.length, 1);
    assert.equal(full.comments[0].time, 30.5);
    assert.equal(full.comments[0].text, "受控样本");
    assert.equal(full.comments[0].mode, 2);
    assert.equal(full.comments[0].color, "#00FF00");

    // A fresh manual search has no progress capability and still gets the complete catalogue.
    for (const timer of waits.values()) clearTimeout(timer);
    waits.clear();
    const {group, ...manualHost} = context.DanmakuHost;
    context = vm.createContext({__ctSearchMs: 450, DanmakuHost: manualHost},
        {codeGeneration: {strings: false, wasm: false}});
    vm.runInContext(script.toString("utf8"), context, {timeout: 2000, filename: "engine.js"});
    const manual = await context.OmniDanmakuEngine.search({keyword});
    assert.equal(groups.length, 1);
    assert.equal(searches, 2);
    assert.equal(details, 4);
    assert.deepEqual(Array.from(manual.animes, row => row.animeTitle),
        Array.from(result.animes, row => row.animeTitle));
    await nativeWindow();
    await iqiyiWindow();
    for (const timer of waits.values()) clearTimeout(timer);
    waits.clear();
    await mobileCaptions();
    await mobileCatalogue();
    await mobileMango();
    await supplemental();
}
const watchdog = setTimeout(() => {throw Error("engine timeout")}, 10000);
check().then(() => console.log("Mobile danmu engine mock passed"))
    .catch(error => {console.error(error);process.exitCode = 1;})
    .finally(() => {
        clearTimeout(watchdog);
        for (const timer of waits.values()) clearTimeout(timer);
    });
