// SPDX-License-Identifier: GPL-3.0-only
// Offline contract tests. Execute the two production scripts including the
// network planner and parsers, but answer every request with synthetic data.
"use strict";
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const vm = require("node:vm");
const dir = path.resolve(__dirname, "../shared/script-host/danmu");
const scripts = ["protocol.js","engine.js"].map(file => fs.readFileSync(path.join(dir,file),"utf8"));

function nodeMachine() {
  const context = vm.createContext({
    __ctRandom:n => crypto.randomBytes(n).toString("base64"),
    __ctDecode:(raw,encoding) => new TextDecoder(encoding).decode(Buffer.from(raw,"base64"))
  }, {codeGeneration:{strings:false,wasm:false}, microtaskMode:"afterEvaluate"});
  const evaluate = code => vm.runInContext(code,context,{timeout:5000});
  scripts.forEach(evaluate);
  let begin = true;
  return {step(data) {
    context.input = JSON.stringify(data);
    evaluate(begin ? "ctDanmu.begin(input)" : "ctDanmu.tick(input)");
    begin = false;
    return JSON.parse(evaluate("ctDanmu.take()"));
  }, close() {}};
}
const origin = host => "https://" + host;
const json = body => ({status:200,headers:{"content-type":"application/json"},bodyText:JSON.stringify(body)});
const query = (host,subpath,index) => ({method:"window",url:origin(host)+subpath,index});

async function suite(machine = nodeMachine) {
  async function run(input,handle) {
    const engine = machine();
    const seen = [], previews = [];
    try {
      let data = input;
      for (let attempt=0; attempt<30; attempt++) {
        const out = await engine.step(data);
        previews.push(...out.groups);
        if (out.result) return {...out.result, seen, previews, pauses:out.pauses};
        data = [];
        for (const task of out.work) {
          const url = new URL(task.url);
          assert.equal(url.protocol,"https:");
          assert.ok(!url.username && !url.password && !url.port && !url.hash);
          assert.ok(task.timeout > 0 && task.timeout <= 8000);
          assert.equal(task.headers.authorization,undefined);
          seen.push(url.hostname+url.pathname);
          data.push([task.id,JSON.stringify(handle(url,task))]);
        }
        if (!data.length && out.wait > 0) {
          assert.ok(out.wait <= 1000);
          await new Promise(resolve=>setTimeout(resolve,out.wait+1));
        }
      }
      assert.fail("loop did not terminate");
    } finally {
      await engine.close();
    }
  }

  // Only Mango answers. The two main editions must not merge. The displayed
  // date is not an array offset, and position 1 belongs to the second issue.
  const title = "联调样片";
  const catalog = await run({method:"search",title,year:2026,episode:"20261022 第2期"},u => {
    if (u.hostname === "mobileso.bz.mgtv.com") {
      return json({code:200,data:{contents:[{type:"mediaRebirthV2",data:[
        {clipId:321,title,source:"",desc:["类型: 综艺 / 2026"]},
        {clipId:654,title:title+" 沉浸版",source:"",desc:["类型: 综艺 / 2026"]}
      ]}]}});
    }
    if (u.hostname === "pcweb.api.mgtv.com") {
      const cid = u.searchParams.get("collection_id");
      assert.ok(["321","654"].includes(cid));
      const part = (video_id,t1) => ({src_clip_id:cid,video_id,t1,t2:"2026-10-22"});
      return json({code:200,data:{cur:{cid},tab_m:[],list:[
        part(20,"第2期"),part(10,"第1期"),part(11,"第1期 抢鲜版")
      ]}});
    }
    return {error:"unavailable"};
  });
  assert.ok(catalog.previews.some(group => group.some(s => s.source === "imgo")));
  const choices = catalog.shows.filter(s => Number.isInteger(s.auto));
  assert.equal(choices.length,1);
  const selected = choices[0].episodes[choices[0].auto];
  assert.match(selected.title,/2026-10-22 第2期/);
  assert.equal(selected.url,origin("www.mgtv.com")+"/b/321/20.html");
  const mango = {method:"window",url:selected.url,index:3};
  const one = await run(mango,u => {
    assert.equal(u.searchParams.get("time"),"60000");
    assert.equal(u.searchParams.get("vid"),"20");
    return json({status:0,data:{interval:60,next:120000,items:[
      {time:119999,content:"末条"}, {time:60000,content:"首条",v2_position:1},
      {time:120000,content:"下一分钟"}, {time:90000,content:"第二段"},
    ]}});
  });
  assert.deepEqual([one.first,one.last,one.seen.length],[2,3,1]);
  assert.deepEqual(one.rows.map(([t,m,,s])=>[t,m,s]),[[60000,5,"首条"],[90000,1,"第二段"],[119999,1,"末条"]]);
  const empty = await run(mango,()=>json({status:0,data:{interval:60,next:120000,items:null}}));
  assert.deepEqual(empty.rows,[]);
  const bad = await run(mango,()=>json({status:0,data:{interval:60,next:60000,items:null}}));
  assert.equal(bad.failed,true);

  const qq = query("v.qq.com","/x/cover/series/a1234567890.html",1);
  const short = await run(qq,u=>{
    if (u.pathname.includes("/base/")) return json({segment_index:{
      start:{segment_name:"0/30000",segment_start:"0"},
      middle:{segment_name:"30000/60000",segment_start:"30000"},
      end:{segment_name:"60000/90000",segment_start:"60000"},
    }});
    assert.ok(u.pathname.endsWith("/30000/60000"));
    return json({barrage_list:[
      {time_offset:30000,content:"同一秒",content_style:{position:2,color:"0xff123456"}},
      {time_offset:"30000",content:"同一秒",content_style:'{"position":3,"color":"#0000ff"}'},
      {time_offset:"60000",content:"下一段"}
    ]});
  });
  assert.equal(short.seen.length,2);
  assert.deepEqual(short.rows,[[30000,5,0x123456,"同一秒"],[30000,4,255,"同一秒"]]);

  const sohu = await run(query("tv.sohu.com","/item/1.html?vid=2",1),u => {
    assert.equal(u.searchParams.get("vid"),"2");
    return json({status:1,info:{vid:"2",comments:[{v:10,c:"第一段"},{v:"59.999",c:"第二段"},{v:60,c:"下一分钟"}]}});
  });
  assert.deepEqual(sohu.rows.map(row=>row[0]),[10000,59999]);
  const le = query("www.le.com","/ptv/vplay/2.html",5);
  const minute = await run(le,u=>({
    status:200,headers:{},bodyText:u.searchParams.get("callback")+'({"code":200,"data":{"list":[{"start":150,"txt":"五分钟"}]}});'
  }));
  assert.deepEqual([minute.first,minute.last,minute.rows[0][0]],[0,9,150000]);
  assert.equal((await run(le,()=>({status:200,headers:{},bodyText:'vjs_1({"code":200,"data":{"list":[]}});'}))).failed,true);

  const list = query("webapi.miguvideo.com","/gateway/live_barrage/videox/barrage/v2/list/3/5",1);
  const realTime = await run(list,u=>{
    assert.ok(u.pathname.endsWith("/30/60/020"));
    return json({body:{result:[{playtime:31,msg:"早"},{playtime:60,msg:"下一段"}]}});
  });
  assert.deepEqual(realTime.rows.map(row=>row[0]),[31000]);

  const file = query("static-dm.qwdjapp.com","/v1/produce/danmu/EPISODE/17",3);
  const whole = await run(file,()=>json(Array.from({length:13001},(_,i)=>({
    p:(i/10)+",1,0,16777215", d:"样片"+i
  }))));
  assert.ok(whole.full && whole.rows.length <= 12000);
  assert.equal(whole.rows[0][0],0);
  assert.equal(whole.rows.at(-1)[0],1300000);
  assert.ok(whole.rows.some(([t])=>t>=90000 && t<120000));

  const bili = query("www.bilibili.com","/video/BV1234567890",12);
  const failed = await run(bili,u => u.pathname.endsWith("/view")
    ? json({code:0,data:{pages:[{cid:128,duration:720}]}})
    : {status:429,headers:{"content-type":"text/html"},retryAfter:135,bodyBase64:"e30="});
  assert.equal(failed.failed,true);
  assert.equal(failed.pauses["bili-segment"],135);
  const paused = await run({...bili,paused:["bili-segment"]},u=>{
    assert.ok(!u.pathname.endsWith("/seg.so"));
    return json({code:0,data:{pages:[{cid:128,duration:720}]}});
  });
  assert.equal(paused.failed,true);

  for (const url of ["file:///media","http://invalid.test","/not-a-url",origin("private.invalid")+"/"]) {
    const unusable = await run({method:"window",url,index:0},()=>assert.fail("unexpected request"));
    assert.equal(unusable.failed,true);
  }
  console.log("PASS packaged engine catalog, segment bounds, full files, invalid data and backoff");
}
module.exports = {suite};
if (require.main === module) suite().catch(err=>{ console.error(err); process.exitCode=1; });
