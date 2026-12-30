// SPDX-License-Identifier: GPL-3.0-only
// Offline engine fixture. No real application data, fetch, storage or module loader in the VM.
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const asset = path.join(__dirname, "../src/main/assets/local_danmaku/engine.js");
const runtime = path.join(__dirname, "../src/main/java/com/cloud/movie/tv/TvDanmuScript.java");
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

    // An overloaded introduction must not turn the quieter ending into blank seconds.
    const burst = [];
    for (let i = 0; i < 6015; i++) {
        const ms = i < 6000 ? 690000 + Math.floor(i / 400) * 1000 + (i % 400) * 2 : 705000 + (i - 6000) * 1000;
        const body = Buffer.from("issue-" + i);
        const item = [16, ...varint(ms), 24, 1, 40, ...varint(0xffffff), 58, body.length, ...body];
        burst.push(Buffer.from([10, ...varint(item.length), ...item]));
    }
    binary = Buffer.concat(burst.reverse()).toString("base64");
    const mixed = await native({url, startMs: 690000, endMs: 720000});
    assert.equal(mixed.comments.length, 600);
    assert.equal(new Set(mixed.comments.map(row => Math.floor(row.time))).size, 30);
    assert.equal(mixed.comments.filter(row => row.time >= 705).length, 15);
    assert.equal(mixed.comments[0].time, 690);
    assert.equal(mixed.comments[599].time, 719);
    assert.ok(mixed.comments.every((row, i, all) => !i || all[i-1].time <= row.time));
    assert.equal(new Set(mixed.comments.map(row => row.text)).size, 600);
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

async function mangoEntriesAndWindows() {
    const title = "纸上航线";
    const pages = [], minutes = [];
    let preview, bad;
    const host = context.DanmakuHost;
    host.group = json => {preview = JSON.parse(json).animes;};
    host.request = (id, url) => {
        const {hostname, pathname, searchParams: query} = new URL(url);
        let body = {code: 200, data: {}};
        if (hostname === "mobileso.bz.mgtv.com" && pathname === "/aphone/search/rebirth/v2") {
            const card = {clipId: "123", title, source: "imgo", desc: ["类型: 综艺 / 2026"]};
            body.data.contents = [
                {type: "mediaRebirthV2", data: [card, {...card, clipId: "../5"}, {...card, source: "other", clipId: "6"}]},
                {type: "mediaRebirthV3", data: [card, {...card, clipId: 777, title: title + " 沉浸版"}]}
            ];
        } else if (hostname === "pcweb.api.mgtv.com" && pathname === "/variety/showlist") {
            const cid = query.get("collection_id"), month = query.get("month"), page = query.get("page");
            pages.push([cid, month, page]);
            const row = (video_id, t1, t2 = "2026-11-05") => ({video_id, src_clip_id: Number(cid), t1, t2});
            if (cid === "777") body.data.list = [row(778, "沉浸版上")];
            else if (!month) {
                body.data.tab_m = [{m: "202611"}, {m: "202610"}, {m: "202610"}, {m: "../9"}];
                body.data.list = [
                    row(460, "第4期下"), row(459, "第4期上：故事翻篇"), row(459, "第4期上"),
                    row(461, "抢鲜版第5期"), row(462, "第5期加更版"), row("463?x", "第6期"),
                    {...row(464, "第7期"), src_clip_id: 777}, {...row(465, "第8期"), isnew: 2}
                ];
            } else {
                body.data.pageSize = 2;
                body.data.total = 4;
                body.data.list = page === "1"
                    ? [row(458, "第3期下", "2026-10-29"), row(457, "第3期上", "2026-10-29")]
                    : [row(455, "第2期", "2026-10-22"), row(456, "第1期", "2026-10-22")];
            }
        } else if (hostname === "galaxy.bz.mgtv.com" && pathname === "/rdbarrage") {
            const time = Number(query.get("time"));
            minutes.push([query.get("cid"), query.get("vid"), time]);
            const items = time >= 120000 ? null : [
                {time, content: "开头", v2_position: 1, v2_color: {color_left: {r: 0, g: 255, b: 0}}},
                {time: time + 59999, content: "末尾", v2_position: 2},
                {time: time - 1, content: "越界"}, {time: time + 60000, content: "越界"},
                {time, content: "   "}, {content: "缺时间"}, null
            ];
            body = bad || {status: 0, data: {items, interval: 60, next: time + 60000}};
        }
        setImmediate(() => context.__dmHttpComplete(id, JSON.stringify({
            status: 200, headers: {"content-type": "application/json"}, bodyText: JSON.stringify(body)
        })));
    };
    const engine = context.OmniDanmakuEngine;
    const result = await engine.search({keyword: title});
    const mango = result.animes.filter(row => row.source === "imgo");
    assert.equal(mango.length, 2);
    assert.deepEqual(preview, JSON.parse(JSON.stringify(mango)));
    assert.deepEqual(pages.sort(), [["123", "", "1"], ["123", "202610", "1"],
        ["123", "202610", "2"], ["777", "", "1"]]);
    const main = mango.find(row => row.bangumiId === "123");
    const other = mango.find(row => row.bangumiId === "777");
    assert.match(other.animeTitle, /沉浸版/);
    assert.equal(other.__episodes.length, 1);
    assert.deepEqual(Array.from(main.__episodes, row => row.episodeTitle), [
        "【imgo】 2026-10-22 第1期", "【imgo】 2026-10-22 第2期",
        "【imgo】 2026-10-29 第3期上", "【imgo】 2026-10-29 第3期下",
        "【imgo】 2026-11-05 第4期上：故事翻篇", "【imgo】 2026-11-05 第4期下"
    ]);
    const url = main.__episodes[0].url;
    assert.equal(url, "https://www.mgtv.com/b/123/456.html");
    const get = (startMs, page = url) => engine.window({url: page, startMs, endMs: startMs + 30000});
    for (const denied of [url + "?q=1", url + "#more", url.replace("https:", "http:"), url.replace("456", "-5")])
        assert.equal((await get(0, denied)).success, false);
    assert.equal(minutes.length, 0);
    const first = await get(30000);
    assert.equal(first.rangeStartMs, 0);
    assert.equal(first.rangeEndMs, 60000);
    assert.deepEqual(Array.from(first.comments, r => [r.time, r.mode, r.color]),
        [[0, 2, "#00FF00"], [59.999, 1, "#FFFFFF"]]);
    assert.deepEqual(minutes, [["123", "456", 0]]);
    minutes.length = 0;
    const crossing = await get(45000);
    assert.deepEqual(minutes, [["123", "456", 0], ["123", "456", 60000]]);
    assert.deepEqual(Array.from(crossing.comments, r => r.time), [59.999, 60]);
    const empty = await get(120000);
    assert.ok(empty.success && empty.comments.length === 0);
    for (bad of [{status: 1, data: {items: []}}, {data: {}}, {data: {items: null}},
            {data: {items: [], next: 120000}}, {data: {items: [], interval: 30}}])
        assert.equal((await get(0)).success, false);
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
    assert.equal(crowded.comments.length, 6000);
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
    for (const domain of ["youku.com", "iqiyi.com", "bilibili.com", "mgtv.com", "360kan.com"]) {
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
    await mangoEntriesAndWindows();
    await supplemental();
}
const watchdog = setTimeout(() => {throw Error("engine timeout")}, 4000);
check().then(() => console.log("Tv danmu engine mock passed"))
    .catch(error => {console.error(error);process.exitCode = 1;})
    .finally(() => {
        clearTimeout(watchdog);
        for (const timer of waits.values()) clearTimeout(timer);
    });
