// SPDX-License-Identifier: GPL-3.0-only
// Offline tests for the shared Windows and native Apple bridge. No external services.
"use strict";
const assert=require("node:assert/strict");
const crypto=require("node:crypto");
const path=require("node:path");
const fs=require("node:fs");
const vm=require("node:vm");
const dir=path.join(__dirname,"../shared/script-host/danmu");
const bridge=fs.readFileSync(path.join(dir,"protocol.js"),"utf8");
const engine=fs.readFileSync(path.join(dir,"engine.js"));
assert.equal(crypto.createHash("sha256").update(engine).digest("hex"),
  "93ff55bf53865773c9d7487259cd0a870ac7a8583b5b4902ea40ed8aa7b4a374");
const title="后会友期", year=2026;
const origin=host=>"https://"+host;
const page=n=>origin("www.mgtv.com")+"/b/317/"+n+".html";
const show=(labels,name=title,source="imgo")=>({animeTitle:name+"(2026)【综艺】from "+source,year,
  source,__episodes:labels.map((label,i)=>({episodeTitle:label,url:page(10+i)}))});
const regular=show(["【imgo】 2026-10-22 第1期:甲","2026-10-22 第2期:乙","2026-10-29 第3期上:甲",
  "2026-10-29 第3期下:乙", "2026-11-05 第4期加更版"]);
const variant=show(["2026-10-22 沉浸版"],title+" 沉浸版");

function boot(api) {
  const ctx=vm.createContext({OmniDanmakuEngine:api, __ctRandom:()=>"",__ctDecode:()=>""});
  vm.runInContext(bridge,ctx);
  return ctx;
}
async function search(episode,want,rows=[regular,variant],overrides={}) {
  const ctx=boot({search:async()=>({success:true,animes:rows})});
  ctx.ctDanmu.begin(JSON.stringify({method:"search",title,year,episode,...overrides}));
  await new Promise(resolve=>setImmediate(resolve));
  const r=JSON.parse(ctx.ctDanmu.take());
  const picks=r.result.shows.filter(x=>x.auto!=null);
  assert.deepEqual(picks.map(x=>x.auto),want,episode);
  return r.result.shows;
}
(async()=>{
  await search("20261022第1期",[0]);
  await search("２０２６１０２２ 第２期",[1]);
  await search("2026-10-29 第三期（上）",[2]);
  await search("第3期下",[3]);
  for(const label of ["第3期","20261022","1","第1集","20251022第1期","20261029第2期","第1期加更版",
    "20261105 第4期","20260231第2期","沉浸版"]) await search(label,[]);
  await search("20261022第1期",[0],[show(["1022第1期"])]);
  await search("20261022第1期",[],[show(["1021第1期"])]);
  await search("20261022第1期",[],[regular],{generated:true});
  await search("20261022第1期",[],[regular],{year:2025});
  await search("第1集",[0],[show(["后会友期 01","后会友期 02"])]);
  await search("第1集",[],[show(["第1集","第1集"])]);
  await search("第1集",[],[show(["第1集"],title+"第二季")]);
  await search("S02E01",[0],[show(["第1集"],title+"第二季")],{season:2});

  const labels = [
    ["第1期","20261022第1期","20261022(第1期)","第20261022期第01期","2026-10-22 第1期 正片"],
    ["第2期","20261022第2期","20261022(第2期)"],
    ["第3期上","20261029第3期上","20261029(第3期上)","20261029上"],
    ["第3期下","20261029第3期下","20261029(第3期下)","261029下"],
  ];
  for (const [i, aliases] of labels.entries()) {
    for (const label of aliases) await search(label,[i]);
  }
  for (const label of ["20261022上","20261022-01","20261029","20261023(抢鲜版)",
      "20261022抢鲜版第1期","20261022(加更版)","第3期上(二)","第3期上 花絮",
      "20261022第1期未删减","第1期 超前营业","第1期第2期","第3期上下","20261022第1期 20261023"])
    await search(label,[]);
  await search("20261029(第3期上)",[1],[show(["第3期下","第3期上：相聚"])]);
  await search("20261022第1期",[0],[show(["第1期","第2期 20261022"])]);
  await search("20261022第1期",[],[show(["第1期","第1期 20261023"])]);
  await search("20261022第1期",[],[show(["第1期","1021第1期"])]);
  await search("第3期上(二)",[1],[show(["第3期上(一)","第3期上(二)"])]);
  await search("20261022",[],[show(["20261022 第1期"])]);
  await search("20261022",[0],[regular],{hints:["20261022 第1期","20261029 第3期上"]});
  await search("20261022",[],[regular],{hints:["20261022 第1期","20261029 第1期"]});
  await search("20261022",[],[regular],{hints:["20261022 第1期","20261022 第2期"]});
  await search("261029下",[],[regular],{year:0});
  await search("第0集 第1期",[0],[regular]);
  const series=show(["第1集","第2集"],"三体","tencent");
  for (const label of ["S01E01","《三体》第1集","三体 - ０１.1080P.mkv","【qq】001","第1集 格式化"])
    await search(label,[0],[series],{title:"【4K HDR】《三体》（2026）【更新至02集】"});
  for (const label of ["三体2 第1集","另一部第1集","第1部第1集","01-03","第1集/第2集","第1集 抢先","预告片", "第1集(加长版)"])
    await search(label,[],[series],{title:"三体"});
  await search("第1集",[],[series],{title:"三体（2025）",year:2026});
  await search("S01E01",[],[series],{title:"三体",year:0});
  await search("正片",[1],[show(["预告","正片"])],{movie:true});
  await search("正片",[],[show(["另一部电影"])],{movie:true});
  await search("正片",[],[show(["花絮"])],{movie:true});
  const aliases=show(["第1集","第2集"]);
  aliases.__episodes[1].url=aliases.__episodes[0].url;
  await search("第1集",[],[aliases]);
  const direct=show(["后会友期 01"],title,"youku"), duplicate=show(["第1集"],title,"360");
  direct.__episodes[0].url=origin("v.youku.com")+"/v_show/id_Xabc==.html";
  duplicate.__episodes[0].url=origin("v.youku.com")+"/video?vid=Xabc%3D%3D";
  const pair=await search("第1集",[0],[duplicate,direct]);
  assert.equal(pair[1].auto,0); assert.equal(pair[0].episodes[0].url,pair[1].episodes[0].url);
  const blocked=show(["第1集"]);
  for(const url of ["http://local.invalid/test",origin("www.mgtv.com.evil.invalid")+"/b/1/1.html",
      page(2)+"?other=3",origin("www.mgtv.com@other.invalid")+"/b/1/2.html"]) {
    blocked.__episodes[0].url=url;
    assert.deepEqual(await search("第1集",[],[blocked]),[]);
  }
  const flood=Array.from({length:3000},(_,i)=>({time:i/100,text:"ok",mode:0}));
  const ctx=boot({window:async()=>({success:true,rangeStartMs:0,rangeEndMs:60000,comments:
      [...flood,{time:30,text:"B",mode:1,color:"#123456"},{time:31,text:"C",mode:2},
       {time:60,text:"outside"}]})});
  ctx.ctDanmu.begin(JSON.stringify({method:"window",url:page(1),index:0}));
  await new Promise(resolve=>setImmediate(resolve));
  const r=JSON.parse(ctx.ctDanmu.take()).result;
  assert.equal(r.last,1);assert.equal(r.rows.length,1502);
  assert.equal(r.rows[1499][0],29990);
  assert.deepEqual(r.rows[1500],[30000,4,0x123456,"B"]);assert.equal(r.rows[1501][1],5);
  const io=boot({search:()=>new Promise(()=>{})});
  io.ctDanmu.begin(JSON.stringify({method:"search",title}));
  const headers={"Cookie":"private","authorization":"never","Host":"other.invalid","user-agent":"fixture"};
  const call=(id,u)=>io.DanmakuHost.request(id,u,JSON.stringify({headers}));
  const endpoint=origin("m.douban.com")+"/rexxar/api/v2/search";
  call(1,endpoint+"?q=fixture"); call(2,origin("invalid.example")+"/");
  call(3,origin("api.danmu.tv.sohu.com")+"/dmh5/dmListAll");
  call(4,origin("m.douban.com")+"/rexxar/api/v2/other");
  call(5,origin("m.douban.com")+"/rexxar/api/v2/other/../search");
  const work=JSON.parse(io.ctDanmu.take()).work;
  assert.equal(work.length,1);assert.deepEqual(work[0].headers,{"user-agent":"fixture"});
  io.__dmHttpComplete=()=>{};
  io.ctDanmu.tick(JSON.stringify([[1,JSON.stringify({status:429,retryAfter:123})]]));
  call(6,endpoint);
  const after=JSON.parse(io.ctDanmu.take());
  assert.deepEqual(after.pauses,{"m.douban.com":123});assert.equal(after.work.length,0);
  console.log("PASS portable danmu catalog, episode conflicts, windows, transport and retry state");
})().catch(err=>{console.error(err);process.exitCode=1;});
