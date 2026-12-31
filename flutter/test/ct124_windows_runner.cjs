// SPDX-License-Identifier: GPL-3.0-only
// Exercise the Windows VM, host transport seam and bundled assets offline.
"use strict";
const assert = require("node:assert/strict");
const path = require("node:path");
const bundle = process.argv[2] ? path.resolve(process.argv[2]) : null;
const dir = bundle || path.resolve(__dirname, "../../shared/script-host/danmu");
const {run} = require(path.join(bundle || path.resolve(__dirname, "../windows_native"),
    "danmu_runner.cjs"));

// CT-139. Feed synthetic search results through the packaged engine. Only
// caption presence and input order change, never the identity of a video.
async function checkIssues() {
  const json = body => ({status:200, headers:{}, bodyText:JSON.stringify(body)});
  let runs = 0;
  async function search(episode, wanted, {
    captions=3, reverse=false, first="", single="", finalOnly=false, ...options
  }={}) {
    const title = first ? "嫁金钗" : "后会友期";
    const labels = first ? Array.from({length:30}, (_, i) => i ? "第"+(i+1)+"集" : first) :
      ["第1期", "第2期", "第3期上", "第3期下"].map((name, i) =>
        name + ((i >= 2 || (captions & (1 << i))) ? ":样本" + i : ""));
    const dates = first ? [] : ["2026-10-22", "2026-10-22", "2026-10-29", "2026-10-29"];
    if (single) {
      labels.push(single);
      dates.push("2026-12-25");
    }
    const send = async request => {
      const u = new URL(request.url);
      if (u.hostname === "mobileso.bz.mgtv.com") {
        const data = [{clipId:317, title, desc:first ? "电视剧/2026" : "综艺/2026"}];
        if (!first) data.push({clipId:318, title:title+" 沉浸版", desc:"综艺/2026"});
        return json({data:{contents:[{type:"mediaRebirthV2", data}]}});
      }
      if (u.hostname === "pcweb.api.mgtv.com") {
        const cid = u.searchParams.get("collection_id");
        const list = labels.map((t1, i) => ({
          src_clip_id:cid, video_id:10+i, t1, t2:dates[i],
        }));
        return json({data:{list:reverse ? list.reverse() : list}});
      }
      return {error:"unavailable"};
    };
    const groups = [];
    const query = {method:"search", title, year:2026, episode, ...options};
    const result = await run(query, {dir, send, emit:e => {
      if (e.group) groups.push(e.group);
    }});
    const tag = JSON.stringify({episode, first, captions, reverse, options});
    assert.ok(groups.length > 0, tag);
    for (const shows of [groups.flat(), result.shows]) {
      const expected = finalOnly && shows !== result.shows ? null : wanted;
      assert.equal(shows.length, first ? 1 : 2, tag);
      const regular = shows.find(s => !s.title.includes("沉浸版"));
      const selected = shows.filter(s => Number.isInteger(s.auto));
      assert.equal(selected.length, expected == null ? 0 : 1, tag);
      if (expected != null) {
        assert.equal(selected[0], regular, tag);
        assert.ok(regular.episodes[regular.auto].url.endsWith("/317/"+(10+expected)+".html"), tag);
      }
      // The engine may sort by issue. All original captions must still be
      // available for manual selection at the correct page.
      assert.equal(regular.episodes.length, labels.length, tag);
      for (const [i, label] of labels.entries()) {
        const page = regular.episodes.find(p => p.url.endsWith("/317/"+(10+i)+".html"));
        assert.equal(page?.title, first ? label : dates[i]+" "+label, tag);
      }
    }
    runs++;
  }

  for (const [episode, first, wanted] of [
    ["第1集（剪辑版）", "第1集", null],
    ["第1集", "第1集(剪辑版)", null],
    ["第1集", "第1集 片头偏移30秒", null],
    ["第1集 片头偏移30秒", "第1集", null],
    ["第1集(剪辑)", "第1集", null],
    ["第1集（剪辑版）", "第1集(剪辑版)", 0],
    ["第1集", "第1集:重逢", 0],
    ["第1集(加长版)", "第1集", null],
    ["第31集", "第1集", null],
  ]) {
    await search(episode, wanted, {first});
  }
  for (let i = 0; i < 30; i++) {
    await search("第"+(i+1)+"集", i, {first:"第1集", reverse:true});
  }
  for (let captions = 0; captions < 4; captions++) {
    for (const reverse of [false, true]) {
      await search("20261022", null, {captions, reverse});
      await search("20261022第1期", 0, {captions, reverse});
      await search("20261022第2期", 1, {captions, reverse});
    }
  }
  for (const reverse of [false, true]) {
    await search("20261225", 4, {single:"第11期:冬日", finalOnly:true, reverse});
    await search("20261225", 4, {single:"第11期", finalOnly:true, reverse});
    await search("20261225", null, {single:"第11期上", reverse});
    await search("20261225", null, {single:"第11期:剪辑版", reverse});
    await search("20261225", null, {single:"第11期", hints:["20261225第9期"], reverse});
    await search("20261225", null, {single:"第11期", generated:true, reverse});
  }
  await search("20261022", 1, {hints:["20261022第2期"]});
  await search("20261022", null, {hints:["20261022第1期", "20261022第2期"]});
  await search("20261022第1期", null, {generated:true});
  await search("20261029第3期上", 2);
  await search("20261029第3期下", 3);
  for (const episode of ["20261029", "第3期", "1", "20261023(加更版)", "20261030加更版第2期",
      "20261030抢鲜版第2期", "20261022第1期加更版", "20261022第1期沉浸版", "20261023第1期"]) {
    await search(episode, null);
  }
  console.log("PASS Windows issue identity, previews and manual titles:", runs);
}

// CT140: synthetic 22+20 catalogue with the two observed release dates.
// The 25th has only immersive episodes; neither is a default for that date.
async function checkDecember() {
  const json = value => ({status:200,headers:{},bodyText:JSON.stringify(value)});
  const title = "后会友期";
  const send = async request => {
    const url = new URL(request.url);
    if (url.hostname === "mobileso.bz.mgtv.com") {
      return json({data:{contents:[{type:"mediaRebirthV2",data:[
        {clipId:417,title,desc:"综艺/2026"},
        {clipId:418,title:title+" 沉浸版",desc:"综艺/2026"}
      ]}]}});
    }
    if (url.hostname === "pcweb.api.mgtv.com") {
      const cid = url.searchParams.get("collection_id"), immersive = cid === "418";
      const count = immersive ? 20 : 22;
      return json({data:{list:Array.from({length:count}, (_,i)=>({
        src_clip_id:cid, video_id:100+i,
        t1:"第"+(i>=count-2 ? 11 : 1+Math.floor(i/2))+"期"+(i%2?"下":"上")+":冬日",
        t2:i>=count-2 ? (immersive?"2026-12-25":"2026-12-24") : "2026-11-"+String(1+i).padStart(2,"0")
      }))}});
    }
    return {error:"unavailable"};
  };
  for (const [name,episode,expected] of [
    [title,"20261225",null],[title,"20261225上",null],[title,"20261225第11期下",null],
    [title,"20261224第11期下","/417/121.html"],[title+" 沉浸版","20261225",null],
    [title+" 沉浸版","20261225第11期上","/418/118.html"],
    [title+" 沉浸版","2026-12-25 第11期下:冬日","/418/119.html"],
    [title+"沉浸","20261225第11期下","/418/119.html"],
    [title,"20261225沉浸版第11期上","/418/118.html"],
    [title+" 沉浸版","20261224第11期上",null],
  ]) {
    const result=await run({method:"search",title:name,year:2026,episode},{dir,send});
    if (name === title && episode === "20261225") assert.deepEqual(result.shows.map(s=>s.episodes.length).sort(),[20,22]);
    const selected=result.shows.filter(s=>Number.isInteger(s.auto));
    assert.equal(selected.length,expected ? 1 : 0,name+" "+episode);
    if (expected) assert.ok(selected[0].episodes[selected[0].auto].url.endsWith(expected));
  }
  console.log("PASS CT140 10 December title, edition and part checks");
}

async function check() {
  await checkDecember();
  await checkIssues();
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
