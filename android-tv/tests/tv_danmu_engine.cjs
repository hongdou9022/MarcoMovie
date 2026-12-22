// SPDX-License-Identifier: GPL-3.0-only
// Offline engine fixture. No real application data, fetch, storage or module loader in the VM.
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const asset = path.join(__dirname, "../src/main/assets/local_danmaku/engine.js");
const runtime = path.join(__dirname, "../src/main/java/com/pilipala/marcomovie/TvDanmuScript.java");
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
            } else if (host === "api.web.360kan.com") {
                assert.equal(new URL(url).searchParams.get("site"), "qq");
                const record = (number, id) => ({playlink_num: number,
                    url: "https://v.qq.com/x/cover/other/" + id + ".html"});
                data = {data: {allepidetail: {qq: [
                    record("9", "x0123456789"), record("7", "y0123456789"),
                    record("5", "y0123456789"), record("4", "z0123456789"),
                    record("4", "d0123456789"), record("2", "e0123456789"),
                    record("12", "m0123456789"), record("14", "u0123456789")
                ]}}};
            } else if (host === "api.so.360kan.com") {
                // This source only responds after the Tencent group is published.
                const rows = [{titleTxt: keyword, cat_name: "电视剧", id: "41235",
                    year: 2024, seriesSite: "qq", en_id: "demo_41235", seriesPlaylinks: [
                        {playlink_num: "12", url: "https://v.qq.com/x/cover/other/u0123456789.html"},
                        {url: "https://v.qq.com/x/cover/other/x0123456789.html"},
                        {url: "https://v.qq.com/x/cover/other/y0123456789.html"},
                        {url: "https://v.qq.com/x/cover/other/z0123456789.html"},
                        {url: "https://v.qq.com/x/cover/other/e0123456789.html?item=other"},
                        // The original short list has the only explicit #12 and conflicts with both details.
                        {url: "https://v.qq.com/x/cover/other/m0123456789.html"},
                        {url: "http://v.qq.com/x/cover/other/u0123456789.html"}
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

async function biliEntries() {
    // Titles can carry their own subtitle. Keep genuine repeats inside one field.
    context.DanmakuHost.request = (id, url) => {
        const {hostname, pathname, searchParams} = new URL(url);
        let data = {};
        if (hostname === "api.bilibili.com" && pathname.endsWith("/search/type")
                && searchParams.get("search_type") === "media_bangumi") {
            data.result = [{title: keyword, pubdate: "2024", season_type_name: "国创",
                season_id: 123, ep_size: 3, eps: [
                    {id: 3, title: "3", long_title: "回家 回家"},
                    {id: 1, title: "第1话 山里的夏天", long_title: "山里的夏天"},
                    {id: 2, title: "2", long_title: "第一次出发"}
                ]}];
        }
        setImmediate(() => context.__dmHttpComplete(id, JSON.stringify({
            status: 200, headers: {"content-type": "application/json"},
            bodyText: JSON.stringify({code: 0, data})
        })));
    };
    const result = await context.OmniDanmakuEngine.search({keyword});
    const episodes = result.animes.find(row => row.source === "bilibili").__episodes;
    assert.equal(episodes.length, 3);
    const title = id => episodes.find(row => row.url.includes("/ep" + id)).episodeTitle;
    assert.match(title(1), /第1话 山里的夏天$/);
    assert.match(title(2), /第2话 第一次出发$/);
    assert.match(title(3), /第3话 回家 回家$/);
}

async function nativeWindow() {
    const text = Buffer.from("离线分片");
    const row = [16, ...varint(360250), 24, 1, 40, ...varint(0xffffff), 58, text.length, ...text];
    let binary = Buffer.from([10, ...varint(row.length), ...row]).toString("base64");
    const requested = [];
    context.DanmakuHost.request = (id, url) => {
        const target = new URL(url);
        requested.push(target);
        let response;
        if (target.pathname === "/x/web-interface/view") {
            response = {status: 200, headers: {"content-type": "application/json"},
                bodyText: JSON.stringify({code: 0, data: {pages: [{cid: 12345, duration: 720}]}})};
        } else if (target.pathname === "/x/v2/dm/web/seg.so") {
            response = {status: 200, headers: {"content-type": "application/octet-stream"},
                bodyBase64: binary};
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

    // A busy six-minute segment can exceed the upstream whole-result prefix limit.
    // The last half minute must still render even if all earlier rows were out of range.
    const rows = [];
    for (let i = 0; i < 21000; ++i) {
        const time = i < 20000 ? 360000 + i * 10 : 690000 + (20999 - i) * 20;
        const body = Buffer.from("row-" + i);
        const item = [16, ...varint(time), 24, 1, 40, ...varint(0xffffff), 58, body.length, ...body];
        rows.push(Buffer.from([10, ...varint(item.length), ...item]));
    }
    binary = Buffer.concat(rows).toString("base64");
    const dense = await native({url, startMs: 690000, endMs: 720000});
    assert.equal(dense.success, true);
    assert.equal(dense.comments.length, 600);
    assert.equal(dense.comments[0].time, 690);
    assert.equal(dense.comments[599].time, 709.98);
    assert.ok(dense.comments.every((row, i, all) => i === 0 || all[i-1].time < row.time));
    assert.equal(dense.rangeStartMs, undefined);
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
    assert.ok(requests.has("api.web.360kan.com"));
    const mapped = result.animes.find(row => row.source === "360").__episodes;
    assert.equal(mapped.length, 7);
    const title = id => mapped.find(row => row.url.includes("/" + id + "0123456789")).episodeTitle;
    assert.match(title("u"), /第12集/);
    assert.match(title("x"), /第9集/);
    for (const id of ["y", "z", "e", "m"]) assert.match(title(id), /未标集号/);
    const repeat = mapped.filter(row => row.url.includes("/u0123456789"));
    assert.equal(repeat.length, 2);
    assert.match(repeat[1].episodeTitle, /未标集号/);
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
    for (const timer of waits.values()) clearTimeout(timer);
    waits.clear();
    context = vm.createContext({__ctSearchMs: 650, DanmakuHost: manualHost},
        {codeGeneration: {strings: false, wasm: false}});
    vm.runInContext(script.toString("utf8"), context, {timeout: 2000, filename: "engine.js"});
    await biliEntries();
    await nativeWindow();
    await iqiyiWindow();
}
const watchdog = setTimeout(() => {throw Error("engine timeout")}, 4000);
check().then(() => console.log("Tv danmu engine mock passed"))
    .catch(error => {console.error(error);process.exitCode = 1;})
    .finally(() => {
        clearTimeout(watchdog);
        for (const timer of waits.values()) clearTimeout(timer);
    });
