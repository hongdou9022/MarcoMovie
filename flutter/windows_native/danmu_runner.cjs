// SPDX-License-Identifier: GPL-3.0-only
// Runs only the reviewed assets shipped next to this runner. Query text stays on stdin.
"use strict";
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const https = require("node:https");
const crypto = require("node:crypto");
const MAX_RESPONSE = 4 * 1024 * 1024;
const FAILURE = {error:"unavailable"};

function source(dir, name, expected) {
  const data = fs.readFileSync(path.join(dir,name));
  if (crypto.createHash("sha256").update(data).digest("hex") !== expected) throw Error("asset");
  return data.toString("utf8");
}

function transport(request, signal) {
  return new Promise((resolve, reject) => {
    const url = new URL(request.url);
    if (url.protocol !== "https:" || url.username || url.password || url.port || url.hash ||
        Buffer.byteLength(request.body) > 512*1024) return reject(Error("address"));
    const call = https.request(url,{method:request.method, headers:request.headers, signal}, res => {
      const status=res.statusCode;
      if (status>=300 && status<400 || Number(res.headers["content-length"])>MAX_RESPONSE) {
        res.destroy();
        reject(Error("response"));
        return;
      }
      const pieces=[];
      let size=0;
      res.on("error",reject);
      res.on("data",chunk=>{
        if ((size+=chunk.length)>MAX_RESPONSE) res.destroy(Error("size"));
        else pieces.push(chunk);
      });
      res.on("end",()=>{
        try {
          const data=Buffer.concat(pieces);
          const headers={"content-type":res.headers["content-type"] || ""};
          if (url.hostname === "acs.youku.com") {
            const pairs=(res.headers["set-cookie"] || []).map(s=>s.split(";")[0])
              .filter(s=>/^_m_h5_tk(?:_enc)?=[a-zA-Z0-9_.%-]+$/.test(s));
            if (pairs.length) headers["set-cookie"]=pairs.join(";")+";";
          }
          const value={status,headers,retryAfter:Number(res.headers["retry-after"])||0};
          if (request.binary) value.bodyBase64=data.toString("base64");
          else value.bodyText=url.hostname==="pl.hd.sohu.com" ?
            new TextDecoder("gb18030").decode(data) : data.toString("utf8");
          resolve(value);
        } catch (e) { reject(e); }
      });
    });
    call.on("error",reject);
    call.end(request.body || undefined);
  });
}

// The shared matcher allows a missing subtitle on a numbered episode.
// An explicit edit or timeline offset is not an optional subtitle.
function cutMarkers(label) {
  const text = String(label || "").normalize("NFKC").replace(/\s+/g,"").toLowerCase();
  const markers = /剪辑版|\(剪辑\)|【剪辑】|\[剪辑\]|(?<=[集期话])剪辑$|(?:片头|时间轴)?偏移[+−-]?\d+(?:\.\d+)?(?:毫秒|秒|ms|s)?/g;
  return (text.match(markers) || []).join("|");
}

function checkCuts(shows, requested) {
  for (const show of shows) {
    if (!Number.isInteger(show.auto)) continue;
    const page = show.episodes[show.auto];
    // Only revoke an automatic pick. The original list and manual IDs survive.
    if (cutMarkers(page.title) !== requested) delete show.auto;
  }
}

// Android accepts a bare air date when the complete directory proves one
// ordinary issue. Never infer it from list position or a streaming preview.
// Recheck that hint in the pinned matcher without issuing a second search.
function confirmAirDate(shows, query, protocol) {
  if (query.generated || query.movie || shows.some(s => Number.isInteger(s.auto))) return;
  const edition = datedEdition(query);
  if (edition !== query) {
    // Keep the original public search and all manual candidates intact.
    // Only recheck pages explicitly marked as the same date and edition.
    const day = value => value.normalize("NFKC").replace(/[-./年月\s]/g,"").match(/20\d{6}/)?.[0];
    const target = day(query.episode);
    return recheckDirectory(shows, edition, protocol, (show, page) =>
      /沉浸版/.test(show.title) && target && target === day(page.title));
  }
  const date = /^(20\d\d)[-./年]?(\d\d)[-./月]?(\d\d)(?:日|期)?$/.exec(String(query.episode || "").trim());
  if (!date) return;
  const iso = date.slice(1).join("");
  const issues = new Set(), eligible = new Map();
  const key = title => title.normalize("NFKC")
    .replace(/(?:\((?:19|20)\d\d\))?(?:【[^】]{1,24}】)?\s*from [a-z0-9_-]+$/i,"")
    .replace(/\s+/g,"").toLowerCase();
  const exact = /^(20\d\d)[-./年]?(\d\d)[-./月]?(\d\d)日?\s*第\s*(\d{1,4})\s*期(?:\s*[:：]\s*.+)?$/;
  for (const show of shows) {
    if (key(show.title) !== key(query.title) ||
        (query.year && show.year && query.year !== show.year)) continue;
    const sameDay = show.episodes.filter(ep =>
      ep.title.normalize("NFKC").replace(/[-./年月\s]/g,"").includes(iso));
    if (!sameDay.length) continue;
    if (sameDay.length !== 1) return;
    const match = exact.exec(sameDay[0].title.normalize("NFKC").trim());
    if (!match || match.slice(1,4).join("") !== iso || !Number(match[4]) ||
        /加更|抢[鲜先]|剪辑|沉浸|预告|花絮|纯享|精编|番外|偏移|上下篇/.test(sameDay[0].title)) return;
    issues.add(Number(match[4]));
    eligible.set(show, sameDay[0].url);
  }
  if (issues.size !== 1) return;
  const hints = [...(query.hints || []), iso+"第"+[...issues][0]+"期"];
  recheckDirectory(shows, {...query,hints}, protocol, (show, page) =>
    eligible.get(show) === page.url);
}

function recheckDirectory(shows, query, protocol, accepts) {
  const animes = shows.map(s=>({source:s.source,animeTitle:s.title,year:s.year,
    __episodes:s.episodes.map(ep=>({episodeTitle:ep.title,url:ep.url}))}));
  const ctx = vm.createContext({input:JSON.stringify(query), rows:JSON.stringify(animes)},
    {codeGeneration:{strings:false,wasm:false},microtaskMode:"afterEvaluate"});
  vm.runInContext(protocol,ctx,{timeout:100});
  vm.runInContext('globalThis.OmniDanmakuEngine={search:()=>({success:true,animes:JSON.parse(rows)})};ctDanmu.begin(input)',ctx,{timeout:100});
  const checked = JSON.parse(vm.runInContext("ctDanmu.take()",ctx,{timeout:100})).result?.shows;
  if (!checked || checked.length !== shows.length) return;
  for (const [i, show] of shows.entries()) {
    const next = checked[i], index = next.auto;
    const page = show.episodes[index];
    if (Number.isInteger(index) && page && show.source === next.source &&
        next.title === show.title && next.episodes[index]?.url === page.url &&
        next.episodes[index]?.title === page.title && accepts(show, page)) show.auto = index;
  }
}

// Some public sites keep the cut on the dated episode and others on the
// series. Transfer only an explicit marker, never infer it from a weekday.
function datedEdition(query) {
  if (query.method !== "search" || query.generated || query.movie) return query;
  const title = String(query.title || "").trim();
  const label = String(query.episode || "").normalize("NFKC").trim();
  if (!/20\d\d[-./年]?\d\d[-./月]?\d\d/.test(label)) return query;
  const marker = /沉浸(?:版)?$/;
  const bareTitle = title.replace(marker,"").trim();
  const episode = label.replace(/^(20\d\d[-./年]?\d\d[-./月]?\d\d日?)\s*沉浸版\s*(?=第\d+期[上下])/,"$1");
  if (!bareTitle || (!marker.test(title) && label === episode)) return query;
  const normalized = bareTitle+" 沉浸版";
  if (title === normalized && label === episode) return query;
  return {...query,title:normalized,episode};
}

async function run(query, {dir=__dirname,send=transport,emit=()=>{}}={}) {
  const search=query.method==="search";
  const requestedCut=search ? cutMarkers(query.episode) : "";
  const end=Date.now()+(search?(query.supplement?4700:6500):9000);
  const runtime=vm.createContext({
    __ctRandom:n=>crypto.randomBytes(n).toString("base64"),
    __ctDecode:(s,enc)=>new TextDecoder(enc).decode(Buffer.from(s,"base64"))
  },{codeGeneration:{strings:false,wasm:false},microtaskMode:"afterEvaluate"});
  function evaluate(expr) {
    const timeout=end-Date.now();
    if(timeout<=0) throw Error("deadline");
    return vm.runInContext(expr,runtime,{timeout});
  }
  const protocol = source(dir,"protocol.js","870efdf15ab962fcdc1e39484689acbcb5e7442e1413e4c2c2ed22a7d5834f96");
  evaluate(protocol);
  evaluate(source(dir,"engine.js","93ff55bf53865773c9d7487259cd0a870ac7a8583b5b4902ea40ed8aa7b4a374"));
  runtime.inputJson=JSON.stringify(query);
  evaluate("ctDanmu.begin(inputJson)");
  let queue=[], bytes=0, wake=null, finished=false, pauses="{}";
  const events=[], inFlight=new Map();
  const complete=(id,value)=>{
    if (finished || !inFlight.delete(id)) return;
    const s=JSON.stringify(value);
    bytes+=s.length;
    events.push([id,s]);
    if (wake) wake();
  };
  function flush() {
    while (queue.length && inFlight.size<8 && !finished) {
      const req=queue.shift(), abort=new AbortController();
      inFlight.set(req.id,abort);
      const timer=setTimeout(()=>abort.abort(),req.timeout);
      Promise.resolve().then(()=>send(req,abort.signal))
        .then(data=>complete(req.id,data),()=>complete(req.id,FAILURE))
        .finally(()=>clearTimeout(timer));
    }
  }
  try {
    for (;;) {
      if (bytes>24*1024*1024) throw Error("budget");
      runtime.replies=JSON.stringify(events.splice(0)); bytes=0;
      evaluate("ctDanmu.tick(replies)");
      const chunk=JSON.parse(evaluate("ctDanmu.take()"));
      // A group can be the last message consumed when its first match is dense.
      // Send rate limits first so cancelling the child cannot lose them.
      const nextPauses=JSON.stringify(chunk.pauses);
      if (nextPauses!==pauses) {
        emit({pauses:chunk.pauses});
        pauses=nextPauses;
      }
      for (const group of chunk.groups) {
        checkCuts(group,requestedCut);
        emit({group});
      }
      if (chunk.result) {
        if (chunk.result.shows) {
          try { confirmAirDate(chunk.result.shows,query,protocol); } catch (_) { /* keep manual catalogue */ }
          checkCuts(chunk.result.shows,requestedCut);
        }
        return {...chunk.result,pauses:chunk.pauses};
      }
      queue.push(...chunk.work);
      for (const id of chunk.abort) {
        if (inFlight.has(id)) {
          inFlight.get(id).abort();
          inFlight.delete(id);
        } else queue=queue.filter(row=>row.id!==id);
      }
      flush();
      if (!events.length && chunk.wait>0) {
        await new Promise(resolve=>{
          const timer=setTimeout(resolve,Math.max(1,Math.min(end-Date.now(),chunk.wait)));
          wake=()=>{ clearTimeout(timer); resolve(); };
        });
        wake=null;
      }
    }
  } finally {
    finished=true;
    for(const active of inFlight.values()) active.abort();
  }
}
module.exports={run};
if (require.main===module) {
  let raw="";
  process.stdin.setEncoding("utf8");
  process.stdin.on("data",s=>{
    raw+=s;
    if(raw.length>16384) process.exit(1);
  });
  const output=v=>process.stdout.write(JSON.stringify(v)+"\n");
  process.stdin.on("end",async()=>{
    try { output({done:await run(JSON.parse(raw),{emit:output})}); }
    catch (_) { output({done:{failed:true}}); }
  });
}
