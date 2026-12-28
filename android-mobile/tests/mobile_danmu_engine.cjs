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
assert.ok(fs.readFileSync(runtime, "utf8").includes('SHA256 = "' + digest + '"'));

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
    for (const domain of ["youku.com", "iqiyi.com", "bilibili.com", "360kan.com"]) {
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
}
const watchdog = setTimeout(() => {throw Error("engine timeout")}, 10000);
check().then(() => console.log("Mobile danmu engine mock passed"))
    .catch(error => {console.error(error);process.exitCode = 1;})
    .finally(() => {
        clearTimeout(watchdog);
        for (const timer of waits.values()) clearTimeout(timer);
    });
