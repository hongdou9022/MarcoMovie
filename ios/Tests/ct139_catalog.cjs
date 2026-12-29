// SPDX-License-Identifier: GPL-3.0-only
// Exercise the bundled protocol's preview and final results with synthetic catalogs.
// No HTTP host, player media, credentials or live engine are involved.
"use strict";
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const bridge = new vm.Script(fs.readFileSync(
    path.resolve(__dirname, "../../shared/script-host/danmu/protocol.js"), "utf8"));
const cases = [];
const title = "周末聚会";
const day = "20261022", next = "20261029";
const first = day + " 第1期", second = day + " 第2期";
const parts = [next + " 第3期上：甲", next + " 第3期下：乙"];
const extras = ["20261023加更版", "20261030抢鲜版第2期", "20261030加更版第2期"];
function response(labels) {
    const episodes = labels.map((episodeTitle, i) => ({
        episodeTitle, url: "https://" + "www.mgtv.com/b/317/" + (100 + i) + ".html"
    }));
    return {success: true, animes: [
        {source: "imgo", animeTitle: title + "(2026)【综艺】from imgo", year: 2026, __episodes: episodes}
    ]};
}
async function sample(labels, episode, expected, hints = [], preview = labels) {
    const api = {search: async () => response(labels)};
    const context = vm.createContext({OmniDanmakuEngine: api, __ctRandom: () => "", __ctDecode: () => ""});
    bridge.runInContext(context);
    context.ctDanmu.begin(JSON.stringify({method: "search", title, year: 2026, episode, hints}));
    context.DanmakuHost.group(JSON.stringify(response(preview)));
    await new Promise(setImmediate);
    const packet = JSON.parse(context.ctDanmu.take());
    if (packet.work.length || packet.groups.length !== 1 || packet.result.shows.length !== 1)
        throw Error("Unexpected catalog fixture");
    cases.push({title, episode, hints, labels: labels.map(s => s.normalize("NFKC")), expected, packet});
}
(async () => {
    for (let mask = 0; mask < 4; ++mask) {
        const pair = [first + (mask & 1 ? "：甲" : ""), second + (mask & 2 ? "：乙" : "")];
        for (const labels of [pair, [...pair].reverse()]) {
            await sample(labels, day, null);
            await sample(labels, first, labels.indexOf(pair[0]));
            await sample(labels, second, labels.indexOf(pair[1]));
            await sample(labels, day, labels.indexOf(pair[1]), [second]);
            await sample(labels, day, null, [first, second]);
        }
    }
    const full = [first, second, ...parts];
    for (const name of [next, "第3期", "1", "20261022沉浸版", ...extras])
        await sample(full, name, null);
    for (const [i, name] of [next + "第3期（上）", "261029下"].entries())
        await sample(full, name, 2 + i);
    for (const [i, name] of extras.entries()) await sample([...full, ...extras], name, full.length + i);
    await sample([day], day, 0);
    await sample([day + "加更版", day], day, 1);
    await sample([day, day + "沉浸版"], day, 0);
    await sample([next + "上", next + "下"], next + "下", 1);
    for (const other of [first, second + "：乙", "2026-10-22 第2期：丙", "20261022(第2期)"]) {
        await sample([day, other], day, null);
        await sample([other, day], day, null);
    }
    await sample([day, second], day, null, [], [day]);
    await sample(["2026-1-9", "2026年1月9日 第2期"], "20260109", null);
    await sample(["20261022", "2026-10-22 第2期"], first, null);
    await sample(["20261022", "2026-10-22 第2期"], day, null, [first]);
    await sample([next + "上", next + "第3期下"], next + "上", 0);
    await sample(["20261022", "2026-10-23 第2期"], day, 0);
    process.stdout.write(JSON.stringify(cases));
})().catch(error => { console.error(error); process.exitCode = 1; });
