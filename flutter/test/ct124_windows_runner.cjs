// SPDX-License-Identifier: GPL-3.0-only
// Exercise the Windows VM, host transport seam and bundled assets offline.
"use strict";
const assert = require("node:assert/strict");
const path = require("node:path");
const bundle = process.argv[2] ? path.resolve(process.argv[2]) : null;
const dir = bundle || path.resolve(__dirname, "../../shared/script-host/danmu");
const {run} = require(path.join(bundle || path.resolve(__dirname, "../windows_native"),
    "danmu_runner.cjs"));

async function check() {
  const requests = [], events = [];
  const hints = ["20261022第1期", "20261029第3期上"];
  const query = {
    method: "search", title: "后会友期", year: 2026, episode: "20261022",
    movie: false, generated: false, supplement: true, hints,
  };
  const send = async request => {
    requests.push(request);
    return {
      status: request.cool === "m.douban.com" ? 429 : 403,
      retryAfter: request.cool === "m.douban.com" ? 120 : 0,
      bodyText: "{}", headers: {},
    };
  };
  const result = await run(query, {dir, send, emit: event => events.push(event)});
  assert.equal(result.pauses["m.douban.com"], 120);
  assert.ok(Object.values(result.pauses).includes(60));
  assert.ok(events[0].pauses, "cool-downs must arrive before the final result");
  assert.deepEqual(events.at(-1).pauses, result.pauses);
  for (const request of requests) {
    const raw = JSON.stringify(request);
    for (const hint of hints) {
      assert.ok(!raw.includes(hint) && !raw.includes(encodeURIComponent(hint)));
    }
  }
  requests.length = 0;
  const paused = Object.keys(result.pauses);
  await run({...query, paused}, {dir, send});
  assert.ok(requests.every(r => !paused.includes(r.cool)));
  requests.length = 0;
  const rejected = await run({method: "window", index: 0, url: "file:///fixture"}, {dir, send});
  assert.equal(rejected.failed, true);
  assert.equal(requests.length, 0);
  console.log("PASS Windows VM, local hints, streaming 403/429, paused retry and window rejection");
}
check().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
