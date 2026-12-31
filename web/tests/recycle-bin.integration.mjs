// Run from web/ after building the admin assets. The only upstream is the map below.
// node tests/recycle-bin.integration.mjs [--browser]
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { readFile, readdir } from "node:fs/promises";
import { resolve, relative } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { build } from "esbuild";
import { Miniflare } from "miniflare";
import { authHeaders, webLogin } from "./web-auth.mjs";

const script = (await build({
  entryPoints: ["worker/src/index.ts"], bundle: true, write: false, format: "esm",
  platform: "browser", external: ["cloudflare:workers"],
})).outputFiles[0].text;
const bootstrap = randomBytes(32).toString("hex"), password = randomBytes(20).toString("hex");
const assets = resolve("dist/admin"), upstream = new Map(), unexpected = [];
const nested = "https://feed.example.invalid/folder/child";
let replays = 0;
const fixture = new Miniflare({
  modules: true, script, compatibilityDate: "2025-11-01", d1Databases: ["DB"],
  durableObjects: { PUBLISHER: {className:"PublishCoordinator", useSQLite:true} },
  queueProducers: { JOBS:"recycle-fixtures" },
  queueConsumers: { "recycle-fixtures":{maxBatchSize:1,maxBatchTimeout:0} },
  bindings: {STAGE:"local", BOOTSTRAP_SECRET:bootstrap, CATALOG_KEY:randomBytes(32).toString("base64")},
  outboundService(req) {
    if (req.url===nested) {
      const headers={etag:'"nested-v1"'};
      if (req.headers.get("if-none-match")===headers.etag) {
        replays++;
        return new Response(null,{status:304,headers});
      }
      return Response.json(upstream.get(nested),{headers});
    }
    if (upstream.has(req.url)) return Response.json(upstream.get(req.url));
    unexpected.push(new URL(req.url).origin);
    return new Response(null,{status:404});
  },
  serviceBindings: {ASSETS:async req => {
    const file = resolve(assets,"."+new URL(req.url).pathname);
    if (relative(assets,file).startsWith("..")) return new Response(null,{status:404});
    try {
      return new Response(await readFile(file),{headers:{"content-type":
        file.endsWith(".js") ? "text/javascript" : file.endsWith(".css") ? "text/css" : "text/html"}});
    } catch {return new Response(null,{status:404});}
  }},
});
const root = await fixture.ready, db = await fixture.getD1Database("DB");
const recycle = "admin/recycle-bin", config = "me/subscription/config";
const vodUrl = "https://media.example.invalid/film", liveUrl = "https://media.example.invalid/news.m3u";
const primary = {key:"first",name:"甲点播",type:1,api:vodUrl,ext:{host:"a",options:[1,2]}};
const alternate = {...primary,key:"second",name:"乙点播",ext:{options:[1,2],host:"a"}};
const unrelated = {...primary,key:"third",name:"独立配置",ext:{host:"b",options:[1,2]}};
const live = {key:"news-a",name:"甲直播",url:liveUrl};
const feedA = "https://feed.example.invalid/a", feedB = "https://feed.example.invalid/b";
const note = "仅管理员可见的备注", tag = "自选分组";
let requests = 0, admin, vip, phone, tv, personal;

async function api(path, auth, body, method = body===undefined ? "GET" : "POST", expected=200, headers={}) {
  const res = await fixture.dispatchFetch(new URL(path.startsWith("/")?path:"/api/v2/"+path,root),{
    method, headers: {...authHeaders(auth),...(body===undefined?{}:{"content-type":"application/json"}),...headers},
    body: body===undefined ? undefined : JSON.stringify(body),
  });
  const raw = await res.text();
  const data = raw ? JSON.parse(raw) : null;
  const codes = Array.isArray(expected)?expected:[expected];
  assert.ok(codes.includes(res.status),method+" "+(path.startsWith("/")?"subscription":path)
    +" expected "+codes+" got "+res.status+" "+(data?.error??""));
  requests++;
  return {data,headers:res.headers};
}
async function initialize() {
  for (const file of (await readdir("migrations")).filter(x=>x.endsWith(".sql")).sort()) {
    const sql = await readFile("migrations/"+file,"utf8");
    await db.exec(sql.split(/\r?\n/).filter(line=>line.trim()&&!line.trim().startsWith("--")).join("\n"));
  }
  await api("bootstrap",bootstrap,{username:"owner",password},"POST",201);
  admin = await webLogin(fixture,{username:"owner",password});
  for (const username of ["viewer","personal"]) {
    await api("admin/users",admin,{username,role:"vip",password},"POST",201);
  }
  vip = await webLogin(fixture,{username:"personal",password});
  const login = async (username,clientKind) => (await api("auth/login",null,
    {username,clientKind,password,installationId:"qa-"+username+"-"+clientKind})).data.accessToken;
  phone = await login("viewer","android_phone");
  tv = await login("viewer","android_tv");
  personal = await login("personal","android_pad");
}
async function collected(body) {
  const {id,runId} = (await api("admin/feeds",admin,body)).data;
  await waitRun(runId);
  return id;
}
async function refresh(id) {
  await waitRun((await api("admin/feeds/"+id+"/refresh",admin,{},"POST",202)).data.runId);
}
async function waitRun(id) {
  for (let i=0;i<100;i++) {
    const run = (await api("admin/runs/"+id,admin)).data;
    if (run.status==="success") return;
    assert.ok(!["failed","stale"].includes(run.status),"collection failed: "+run.error);
    await sleep(80);
  }
  assert.fail("collector timed out");
}
const catalog = async (who=admin) => (await api("catalog",who)).data;
const bin = async () => (await api(recycle,admin)).data.items;
const urlFor = id => recycle+"/"+id;
const restore = (id,body={},status=200) => api(urlFor(id)+"/restore",admin,body,"POST",status);
const remove = id => api("admin/custom-lines/"+id,admin,{},"DELETE");
const batch = (category,id,edit) => api("admin/catalog/batch",admin,{category,ids:[id],...edit},"PATCH");
const toggle = (category,id,enabled) => api("admin/defaults",admin,{items:[{category,itemId:id,enabled}]},"PATCH");
async function independent(category,itemId,enabled) {
  const {modeRevision} = await catalog(vip);
  await api("me/follow/batch",vip,{items:[{category,itemId}],modeRevision,follow:false,enabled},"PATCH");
}
async function publish(who,target) {
  const generated = (await api("me/subscription/generate",who,{})).data;
  assert.equal(generated.target,target);
  const reply = await api(config,who);
  assert.ok(reply.headers.get("etag"));
  assert.equal(JSON.stringify(reply.data).includes(note),false,"no internal remarks in the client snapshot");
  return reply;
}
function find(items,id) {
  const row=items.find(item=>item.id===id);
  assert.ok(row,"missing line "+id);
  return row;
}
function winner(snapshot,vodId,liveId) {
  assert.deepEqual(snapshot.sites.filter(x=>x.api===vodUrl&&x.ext?.host==="a").map(x=>x.key),
    vodId?["ct_"+vodId]:[],"one effective VOD line");
  assert.deepEqual(snapshot.lives.filter(x=>x.url===liveUrl).map(x=>x.key),
    liveId?["ct_"+liveId]:[],"one effective live line");
  assert.equal(snapshot.sites.filter(x=>x.api===vodUrl&&x.ext?.host==="b").length,1,
    "same API with different playback settings remains distinct");
}
async function checkLine(id,kind,enabled,personalValue) {
  const row = find((await catalog()).items,id);
  assert.deepEqual([row.category,row.priority,row.remark,row.tags,row.enabled],[kind,23,note,[tag],enabled]);
  const mine = find((await catalog(vip)).items,id);
  assert.equal(Object.hasOwn(mine,"remark"),false);
  assert.deepEqual([mine.category,mine.tags,mine.following,mine.enabled],[kind,[tag],false,personalValue]);
}
function checkRemoved(row,kind,enabled,isLive) {
  assert.ok(Number.isSafeInteger(row.removedAt)&&row.removedAt>0);
  assert.deepEqual([row.kind,row.ordinal,row.remark,row.tags,row.enabled,row.live],[kind,23,note,[tag],enabled,isLive]);
  assert.ok(!["payload","api","url","headers","cookie","identity"].some(k=>k in row),"no playback details in recycle listing");
}

async function exerciseApi() {
  await api(recycle,null,undefined,"GET",401);
  await api(recycle,vip,undefined,"GET",403);
  assert.deepEqual(await bin(),[]);
  const keeper = {key:"keep",name:"保留项",type:1,api:"https://media.example.invalid/keep"};
  const orphan = {key:"orphan",name:"脱离来源",type:1,api:"https://media.example.invalid/orphan"};
  upstream.set(feedA,{
    sites:[{...primary,key:"blocked",name:"过滤别名"},primary,{...primary,key:"alias",name:"同源别名"},keeper,orphan],
    lives:[live,{...live,key:"alias",name:"同源直播别名"}],
  });
  upstream.set(feedB,{sites:[alternate,unrelated],lives:[{...live,key:"news-b",name:"乙直播"}]});
  const a = await collected({name:"甲来源",url:feedA,denylist:"过滤别名"});
  const b = await collected({name:"乙来源",url:feedB});
  await batch("feeds",a,{priority:10});
  await batch("feeds",b,{priority:20});
  const initial = (await catalog()).items;
  const first = initial.filter(x=>x.feedId===a);
  assert.deepEqual(first.map(x=>x.name).sort(),[primary.name,keeper.name,live.name,orphan.name].sort(),
    "filter before same-source deduplication");
  const lookup = name => initial.find(x=>x.name===name).id;
  const vodA=lookup(primary.name),vodB=lookup(alternate.name),liveA=lookup(live.name),liveB=lookup("乙直播");
  const orphanId=lookup(orphan.name);
  const effects = async (who,expected) => {
    const {items} = await catalog(who);
    assert.deepEqual([vodA,vodB,liveA,liveB].map(id=>find(items,id).effective),expected,"effective row flags");
  };
  const tagId=(await api("admin/tags",admin,{name:tag},"POST",201)).data.id;
  const edit={priority:23,remark:note,tags:{operation:"add",tagIds:[tagId]}};
  await batch("subscription_lines",vodA,edit);
  await batch("subscription_lines",liveA,edit);
  await effects(admin,[true,false,true,false]);
  const start=await publish(phone,"default");
  winner(start.data,vodA,liveA);
  assert.deepEqual((await api(config,tv)).data,start.data);
  assert.ok(start.data.sites.findIndex(x=>x.name===keeper.name)<start.data.sites.findIndex(x=>x.name===primary.name));
  const oldTag=start.headers.get("etag");
  await api(config,tv,undefined,"GET",304,{"if-none-match":oldTag});
  await independent("subscription_lines",vodA,false);
  await independent("subscription_lines",liveA,false);
  await effects(vip,[false,true,false,true]);
  const own=await publish(personal,"personal");
  winner(own.data,vodB,liveB);
  const link = new URL((await api("me/subscription/rotate",vip,{})).data.url).pathname;
  assert.deepEqual((await api(link,null)).data,own.data,"share link respects individual choices");
  await toggle("subscription_lines",vodA,false);
  await effects(admin,[false,true,true,false]);
  winner((await publish(phone,"default")).data,vodB,liveA);
  winner((await api(config,tv,undefined,"GET",200,{"if-none-match":oldTag})).data,vodB,liveA);
  await toggle("subscription_lines",vodA,true);
  await toggle("feeds",a,false);
  winner((await publish(tv,"default")).data,vodB,liveB);
  await toggle("feeds",a,true);
  await batch("feeds",a,{priority:30});
  winner((await publish(phone,"default")).data,vodB,liveB);
  await batch("feeds",a,{priority:10});
  winner((await publish(phone,"default")).data,vodA,liveA);
  console.log("PASS filtered aliases, two-source VOD/live selection, priority, fallbacks and personal snapshots");

  upstream.set(feedA,{sites:[keeper],lives:[]});
  await refresh(a);
  const removed=await bin();
  assert.deepEqual(removed.map(x=>x.id).sort(),[vodA,liveA,orphanId].sort());
  for (const [id,isLive] of [[vodA,false],[liveA,true]]) {
    const row=find(removed,id);
    checkRemoved(row,"subscription_lines",true,isLive);
    assert.equal(row.feedName,"甲来源");
    assert.equal(row.feedAvailable,true);
  }
  assert.ok(!(await catalog()).items.some(x=>[vodA,liveA,orphanId].includes(x.id)));
  const exported=(await api("admin/backup",admin)).data;
  assert.ok(exported.lines.some(x=>x.id===vodB)&&!exported.lines.some(x=>[vodA,liveA,orphanId].includes(x.id)),
    "a backup of live configuration excludes the recycle bin");
  winner((await publish(tv,"default")).data,vodB,liveB);
  await api(urlFor(vodA)+"/restore",vip,{},"POST",403);
  await api(urlFor(vodA),vip,{},"DELETE",403);
  await api(urlFor(vodA)+"/restore",{...admin,"X-CSRF-Token":""},{},"POST",403);
  await api(urlFor(vodA),{...admin,"X-CSRF-Token":""},{},"DELETE",403);
  await restore(vodA,{asCustom:"true"},400);
  await restore(vodA,{feedId:b},400);
  await api("admin/catalog/batch",admin,{category:"subscription_lines",ids:[vodA],enabled:false},"PATCH",409);
  await restore(vodA);
  await checkLine(vodA,"subscription_lines",true,false);
  winner((await publish(tv,"default")).data,vodA,liveB);
  await restore(vodA,{},[404,409]);
  await api(urlFor(vodA),admin,{},"DELETE",[404,409]);
  await refresh(a);
  checkRemoved(find(await bin(),vodA),"subscription_lines",true,false);
  const renamed = {...primary,name:"甲点播改名"};
  upstream.set(feedA,{sites:[renamed,keeper],lives:[live]});
  await refresh(a);
  assert.deepEqual((await bin()).map(x=>x.id),[orphanId]);
  await checkLine(vodA,"subscription_lines",true,false);
  await checkLine(liveA,"subscription_lines",true,false);
  const restored=(await publish(phone,"default")).data;
  winner(restored,vodA,liveA);
  assert.equal(restored.sites.find(x=>x.key==="ct_"+vodA).name,renamed.name);
  assert.equal(restored.sites[0].name,keeper.name,"source order cannot erase priority override");
  winner((await publish(personal,"personal")).data,vodB,liveB);
  console.log("PASS collection removal, guarded restore, automatic ID reuse, fresh source name and retained settings");

  const custom=(await api("admin/custom-lines",admin,{
    site:{name:"自定义甲",type:1,api:"https://media.example.invalid/manual"},enabled:false,
  })).data.id;
  await batch("custom_lines",custom,edit);
  await independent("custom_lines",custom,true);
  const visible = snapshot => snapshot.sites.some(x=>x.key==="ct_"+custom);
  assert.equal(visible((await publish(personal,"personal")).data),true);
  assert.equal(visible((await publish(tv,"default")).data),false);
  const backup=(await api("admin/backup",admin)).data;
  await remove(custom);
  const firstRemoval=find(await bin(),custom);
  checkRemoved(firstRemoval,"custom_lines",false,false);
  assert.equal(visible((await publish(personal,"personal")).data),false);
  assert.equal(visible((await api(link,null)).data),false);
  await restore(custom);
  await checkLine(custom,"custom_lines",false,true);
  assert.equal(visible((await publish(personal,"personal")).data),true);
  await remove(custom);
  const stale="?removedAt="+firstRemoval.removedAt;
  await api(urlFor(custom)+stale,admin,{},"DELETE",409);
  await api(urlFor(custom)+"/restore"+stale,admin,{},"POST",409);
  assert.ok(find(await bin(),custom));
  const body={backup,mode:"merge"};
  const preview=(await api("admin/backup/import",admin,body)).data;
  await api("admin/backup/import",admin,{...body,confirm:preview.token});
  await checkLine(custom,"custom_lines",false,true);
  assert.ok(!(await bin()).some(x=>x.id===custom),"backup recovered a recycled ID only once");
  await remove(custom);
  await api(urlFor(custom),admin,{},"DELETE");
  await restore(custom,{},[404,409]);
  assert.ok(!(await bin()).some(x=>x.id===custom));
  assert.ok(!(await catalog(vip)).items.some(x=>x.id===custom));
  assert.equal(visible((await publish(personal,"personal")).data),false);
  console.log("PASS disabled custom line, retained VIP opt-in, subscription removal and irreversible purge");

  upstream.set(feedA,{sites:[keeper],lives:[live]});
  await refresh(a);
  await api("admin/feeds/"+a,admin,{},"DELETE");
  const lost=await bin();
  assert.deepEqual(lost.map(x=>x.id).sort(),[vodA,orphanId].sort(),"deleting a feed does not recycle its active lines");
  assert.equal(find(lost,vodA).feedAvailable,false);
  await restore(vodA,{},409);
  assert.deepEqual(find(await bin(),vodA),find(lost,vodA),"a failed restore does not change the archived item");
  await restore(vodA,{asCustom:true});
  await checkLine(vodA,"custom_lines",true,false);
  assert.equal(find((await catalog()).items,vodA).feedId,null);
  winner((await publish(phone,"default")).data,vodA,liveB);
  winner((await publish(personal,"personal")).data,vodB,liveB);
  assert.deepEqual((await bin()).map(x=>x.id),[orphanId]);
  console.log("PASS unavailable feed conflict and recovery as custom with original ID and personal override");
  return {feedId:b,orphanId};
}

async function checkMediaTypes(feedId) {
  const directory="https://feed.example.invalid/directory";
  const shared={key:"same",name:"同名",type:0};
  upstream.set(directory,{urls:[{url:"./folder/child"}]});
  upstream.set(nested,{video:{logo:"./logo",sites:[{...shared,api:"./dual"}],lives:[{...shared,url:"./dual"}]}});
  const source=await collected({name:"混合订阅",url:directory,denylist:"同名",liveDenylist:"同名",includeList:"同名"});
  const lines=async()=> (await catalog()).items.filter(i=>i.feedId===source);
  const first=await lines();
  assert.deepEqual(first.map(i=>!!i.live),[false],"pinning VOD cannot admit the live namesake");
  const pin=async fields=>waitRun((await api("admin/feeds/"+source,admin,fields,"PATCH")).data.runId);
  await pin({includeList:"",liveIncludeList:"同名"});
  const second=await lines();
  assert.deepEqual(second.map(i=>!!i.live),[true],"pinning live cannot admit the VOD namesake");
  await pin({includeList:"同名"});
  assert.ok(replays>=2,"nested body revalidated on both rule changes");
  assert.deepEqual((await lines()).map(i=>i.id).sort(),[first[0].id,second[0].id].sort());

  // Simulate pre-existing rows with only the persisted fields. Their identities
  // intentionally say nothing about media type. The URLs are all synthetic.
  const origin="https://media.example.invalid/", logo=origin+"logo";
  const old=[
    {name:"FixtureAlpha",url:origin+"a",logo,type:0},
    {name:"合成直播",url:origin+"b",logo,ua:"Fixture/1",type:0},
    {name:"合成直播",api:origin+"b",type:0},
  ];
  await db.batch(old.map((payload,i)=>db.prepare(
    "INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal) VALUES(?,'subscription_lines',?,?,?,?,1,0)")
    .bind("legacy-"+i,feedId,"old-"+i,payload.name,JSON.stringify(payload))));
  const manual=(await api("admin/custom-lines",admin,{live:{name:"手工同名",type:0,url:origin+"paired"}})).data.id;
  const custom=(await api("admin/custom-lines",admin,{site:{name:"手工同名",type:0,api:origin+"paired"}})).data.id;
  await api("admin/custom-lines/"+manual,admin,{site:old[2]},"PATCH",409);
  const backup=(await api("admin/backup",admin)).data;
  const preview=(await api("admin/backup/import",admin,{backup,mode:"merge"})).data;
  assert.ok(preview.counts.lives.skipped>=4&&preview.counts.managedLines.skipped>=2);
  find(backup.lines,"legacy-0").payload={name:old[0].name,type:0,api:origin+"a"};
  await api("admin/backup/import",admin,{backup,mode:"update"},"POST",409);
  for (const who of [admin,vip]) {
    const {items}=await catalog(who);
    for(const [id,kind,live] of [["legacy-0","subscription_lines",true],["legacy-1","subscription_lines",true],
      ["legacy-2","subscription_lines",false],[manual,"custom_lines",true],[custom,"custom_lines",false]]) {
      const item=find(items,id);
      assert.deepEqual([item.category,!!item.live,item.effective],[kind,live,true]);
    }
  }
  for(const [who,target] of [[phone,"default"],[tv,"default"],[personal,"personal"]]) {
    const {sites,lives}=(await publish(who,target)).data;
    assert.ok(sites.every(x=>x.api&&!x.url)&&lives.every(x=>x.url&&!x.api&&!x.ctAlternates));
    const byId=(arr,id)=>arr.find(x=>x.key==="ct_"+id);
    old.forEach((payload,i)=>assert.deepEqual(byId(i===2?sites:lives,"legacy-"+i),{...payload,key:"ct_legacy-"+i}));
    assert.equal(byId(sites,first[0].id).api,"https://feed.example.invalid/folder/dual");
    assert.equal(byId(lives,second[0].id).url,byId(sites,first[0].id).api);
    assert.equal(byId(lives,second[0].id).logo,"https://feed.example.invalid/folder/logo");
    assert.equal(byId(sites,custom).api,byId(lives,manual).url);
    assert.equal(byId(sites,custom).ctAlternates,undefined);
  }
  console.log("PASS nested replay, isolated pins, legacy rows, same-name and dual-purpose device snapshots");
}

async function seedLists(feedId) {
  // Real list actions run through HTTP. Only the additional scroll distance uses direct fixture data.
  for (const category of ["sites","subscription_lines","custom_lines","live"]) {
    const rows = Array.from({length:72},(_,i)=>{
      const id="scroll-"+category+"-"+i, name="滚动测试 "+String(i).padStart(2,"0");
      const payload=category==="live"?{name,url:"https://media.example.invalid/"+id+".m3u"}:
        {name,type:1,api:"https://media.example.invalid/"+id};
      return db.prepare("INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal) VALUES(?,?,?,?,?,?,1,?)")
        .bind(id,category==="live"?"custom_lines":category,category==="subscription_lines"?feedId:null,
          id,name,JSON.stringify(payload),i);
    });
    await db.batch(rows);
  }
}
const row = (page,id) => page.locator('tr[data-item-id="'+id+'"]');
const archived = (page,id) => page.locator('[data-recycle-id="'+id+'"]');
const dialog = page => page.getByRole("dialog");
function submit(page,path,method,action) {
  const reply=page.waitForResponse(r=>new URL(r.url()).pathname==="/api/v2/"+path&&r.request().method()===method);
  return Promise.all([reply,action()]).then(([r])=>assert.equal(r.status(),200,method+" "+path));
}
async function confirm(page,path,method) {
  await submit(page,path,method,()=>dialog(page).locator('button[type="submit"]').click());
  await dialog(page).waitFor({state:"hidden"});
}
async function open(page,section) {
  const title={sites:"影视站",subscription_lines:"托管线路",custom_lines:"自定义线路",live:"直播源",preview:"订阅预览","recycle-bin":"回收站"};
  const narrow=page.viewportSize().width<=860;
  const drawer=page.getByRole("dialog",{name:"导航",exact:true});
  if(narrow){
    await page.getByRole("button",{name:"打开导航",exact:true}).click();
    await drawer.waitFor();
  }
  await page.locator('[data-page="'+section+'"]').click();
  if(narrow)await drawer.waitFor({state:"hidden"});
  await page.getByRole("heading",{name:title[section],exact:true}).first().waitFor();
}

const flashes = new Map();
async function stableSwitch(page,id,control,endpoint,conflict=false) {
  const selector='tr[data-item-id="'+id+'"] [data-switch="'+control+'"]';
  const button=page.locator(selector);
  // A section's heading can render while its initial catalog request is still
  // pending. Sample the baseline only once this switch can be clicked.
  await page.locator(selector+':enabled:not([aria-disabled=true])').waitFor();
  const original=await button.getAttribute("aria-checked");
  const next=conflict?original:original==="true"?"false":"true";
  const method=control==="follow"?"PUT":"PATCH",path="/api/v2/"+endpoint;
  // Hold each phase through multiple paints, even with a very fast local Worker.
  const delay=async route=>{
    const request=route.request(),url=new URL(request.url());
    const saving=url.pathname===path && request.method()===method;
    const reading=url.pathname==="/api/v2/catalog" && request.method()==="GET";
    if(!saving&&!reading)return route.fallback();
    await page.evaluate(async phase=>{
      window.probe.phase=phase;
      for(let i=0;i<6;i++)await new Promise(resolve=>requestAnimationFrame(resolve));
    },saving?"save":"reload");
    if(saving&&conflict)return route.fulfill({status:409,json:{error:"conflict"}});
    return route.fallback();
  };
  await button.evaluate(el=>el.scrollIntoView({block:"center",inline:"center",behavior:"instant"}));
  // Compare live nodes with their own baseline. A toggle next to the edited one
  // may already be disabled by policy; it must not change during this save.
  const before=await page.evaluate(async target=>{
    await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));
    const row=document.querySelector(target).closest("tr");
    const state=el=>{
      const css=getComputedStyle(el);
      return {
        disabled:el.matches(":disabled"),ariaDisabled:el.getAttribute("aria-disabled")==="true",
        opacity:css.opacity,visibility:css.visibility,display:css.display,
      };
    };
    const watched=[];
    const watch=(group,nodes)=>{
      if(!nodes.length)throw Error("No "+group+" to observe");
      for(const el of nodes)watched.push({group,el,initial:state(el)});
    };
    watch("layout",document.querySelectorAll(".application,.shell,.main,.sidebar,.topbar,.workspace,.page-head,.panel,.table-scroll"));
    watch("table",[row.closest("table"),row.closest("tbody"),row]);
    watch("sidebar",document.querySelectorAll(".sidebar button[data-page]"));
    watch("topbar",document.querySelectorAll(".topbar button"));
    watch("heading",document.querySelectorAll(".page-actions button"));
    for(const other of [row.previousElementSibling,row.nextElementSibling]){
      watch("adjacent row",[other]);
      watch("adjacent button",other.querySelectorAll("button"));
    }
    const trace=window.probe={phase:"click",frames:[],changes:new Set(),counts:{}};
    const record=()=>{
      const phase=trace.phase;
      trace.counts[phase]=(trace.counts[phase]||0)+1;
      for(const {el,group,initial} of watched){
        if(!el.isConnected){trace.changes.add(phase+" "+group+" replaced");continue;}
        const current=state(el);
        for(const key of Object.keys(initial))if(current[key]!==initial[key]){
          trace.changes.add(phase+" "+group+" "+key+" "+initial[key]+" -> "+current[key]);
        }
      }
      const el=document.querySelector(target),table=el?.closest(".table-scroll");
      const rect=el?.getBoundingClientRect();
      trace.frames.push(table?[scrollY,scrollX,table.scrollTop,table.scrollLeft,rect.top,rect.left,rect.width,rect.height]:null);
      trace.frame=requestAnimationFrame(record);
    };
    record();
    return trace.frames[0];
  },selector);
  assert.ok(before[0]+before[2]>600,"toggle below the fold");
  if (page.viewportSize().width<500) {
    assert.equal(before[3],0,"VOD and live cards must not require horizontal scrolling");
    assert.ok(await button.evaluate(el=>{
      const table=el.closest(".table-scroll"),row=el.closest("tr");
      return getComputedStyle(row).display==="grid" && table.scrollWidth<=table.clientWidth+1;
    }),"compact catalog actions fit without clipping");
  }
  await page.route("**/api/v2/**",delay);
  try{
    const [response]=await Promise.all([
      page.waitForResponse(r=>new URL(r.url()).pathname===path&&r.request().method()===method),
      button.click(),
    ]);
    assert.equal(response.status(),conflict?409:200);
    if(conflict)await page.getByRole("alert").filter({hasText:"配置已在其他设备更新"}).waitFor();
    await page.locator(selector+'[aria-checked="'+next+'"]:not([aria-disabled=true])').waitFor();
  } finally {await page.unroute("**/api/v2/**",delay);}
  const {frames,changes,counts}=await page.evaluate(async()=>{
    const trace=window.probe;
    trace.phase="settled";
    for(let i=0;i<8;i++)await new Promise(resolve=>requestAnimationFrame(resolve));
    cancelAnimationFrame(trace.frame);
    delete window.probe;
    return {frames:trace.frames,changes:[...trace.changes],counts:trace.counts};
  });
  assert.ok(counts.save>=5&&counts.reload>=5,"both save and reload were sampled: "+JSON.stringify(counts));
  for(const change of changes){
    if(!flashes.has(change))flashes.set(change,new Set());
    flashes.get(change).add(endpoint+" "+(conflict?"409":"200"));
  }
  for (const frame of frames) {
    assert.ok(frame&&frame.every((x,i)=>Math.abs(x-before[i])<=2),
      id+" "+control+" shifted (viewport, table, button) "+JSON.stringify({before,frame}));
  }
}
async function rapidVipSwitches(page,control) {
  const ids=["scroll-subscription_lines-33","scroll-subscription_lines-34"];
  const selector='[data-switch="'+control+'"]';
  const [first,second]=ids.map(id=>row(page,id).locator(selector));
  const path=control==="follow"?"/api/v2/me/follow":"/api/v2/me/selections";
  const method=control==="follow"?"PUT":"PATCH";
  const initial=await catalog(vip);
  const writes=[];
  let release;
  const gate=new Promise(resolve=>{release=resolve;});
  const intercept=async route=>{
    const request=route.request();
    if(request.method()===method){
      const body=request.postDataJSON();
      writes.push({id:body.itemId??body.items[0].itemId,revision:body.modeRevision});
      if(writes.length===1)await gate;
    }
    await route.fallback();
  };
  await page.route(root.origin+path,intercept);
  try {
    await first.evaluate(el=>el.scrollIntoView({block:"center",inline:"center",behavior:"instant"}));
    await Promise.all([
      page.waitForRequest(req=>new URL(req.url()).pathname===path&&req.method()===method),
      first.click(),
    ]);
    // Send real repeat clicks without Playwright waiting for aria-disabled to clear.
    // The Worker has not yet received the first write.
    for(const target of [first,second,second]){
      const box=await target.boundingBox();
      await page.mouse.click(box.x+box.width/2,box.y+box.height/2);
    }
    for(const id of ids)await row(page,id).locator(selector+'[aria-busy="true"]').waitFor();
    assert.deepEqual(writes,[{id:ids[0],revision:initial.modeRevision}],"only the first request can be in flight");
    release();
    for(const id of ids)await row(page,id).locator(selector+'[aria-checked="false"]:not([aria-busy=true])').waitFor();
    const saved=await catalog(vip);
    assert.deepEqual(writes,ids.map((id,i)=>({id,revision:initial.modeRevision+i})),
      "exactly one write per row in click order using the preceding revision");
    assert.equal(saved.modeRevision,initial.modeRevision+2);
    for(const id of ids){
      const item=find(saved.items,id);
      assert.deepEqual([item.following,item.enabled],[false,control==="follow"]);
    }
    assert.equal(await page.getByRole("alert").count(),0);
  } finally {
    release();
    await page.unroute(root.origin+path,intercept);
  }
}

async function checkMediaLists(page,who) {
  const {items}=await catalog(who);
  for(const section of ["subscription_lines","custom_lines","live"]) {
    const expected=items.filter(i=>section==="live"?i.live:!i.live&&i.category===section).map(i=>i.id).sort();
    await open(page,section);
    await row(page,expected[0]).waitFor();
    const ids=await page.locator("tr[data-item-id]").evaluateAll(rows=>rows.map(r=>r.dataset.itemId).sort());
    assert.deepEqual(ids,expected,section+" exact row membership");
    assert.equal(await page.locator(".page-title .count").innerText(),String(expected.length));
    await page.getByRole("checkbox",{name:"勾选全部所见条目"}).check();
    assert.equal(await page.locator(".selection-bar b").innerText(),"已选 "+expected.length+" 项");
    if(section==="live"&&who===admin) {
      await page.locator('[data-action="batch"]').click();
      await page.getByText(/手工添加和采集的直播源需分批操作/).waitFor();
      assert.equal(await dialog(page).count(),0);
    }
    await page.getByRole("button",{name:"清空选择",exact:true}).click();
    if(section!=="live"&&who===vip) {
      await page.getByRole("button",{name:"分类设置"}).click();
      const streams=items.filter(i=>i.category===section&&i.live).length;
      await dialog(page).getByText(expected.length+" 条点播线路和 "+streams+" 个直播源",{exact:false}).waitFor();
      await dialog(page).getByRole("button",{name:"关闭弹窗",exact:true}).click();
    }
  }
  const managed=row(page,"legacy-0");
  if(who===admin) {
    await page.getByLabel("筛选采集来源").selectOption("subscription_lines");
    assert.equal(await row(page,"scroll-live-6").count(),0);
    assert.equal(await managed.getByRole("button",{name:"管理采集来源"}).count(),1);
    assert.equal(await managed.getByRole("button",{name:"编辑"}).count(),0);
    await managed.getByRole("checkbox").check();
    await page.locator('[data-action="batch"]').click();
    await dialog(page).waitFor();
    assert.equal(await dialog(page).getByRole("button",{name:/移入回收站|删除所选/}).count(),0);
    await dialog(page).getByLabel("修改优先级").check();
    await dialog(page).getByLabel("批量优先级").fill("37");
    await confirm(page,"admin/catalog/batch","PATCH");
    assert.equal(find((await catalog()).items,"legacy-0").priority,37);
  } else {
    const follow=managed.locator('[data-switch="follow"]');
    await submit(page,"me/follow","PUT",()=>follow.click());
    await managed.locator('[data-switch="follow"][aria-checked="false"]').waitFor();
    for(const id of ["legacy-1","scroll-live-6"])await row(page,id).getByRole("checkbox").check();
    await page.locator('[data-action="batch"]').click();
    await dialog(page).getByLabel("修改沿用管理员设置").check();
    await confirm(page,"me/follow/batch","PATCH");
    const mine=(await catalog(vip)).items;
    for(const id of ["legacy-0","legacy-1","scroll-live-6"])assert.equal(find(mine,id).following,false);
    assert.equal(find(mine,"legacy-2").following,true);
  }
  await publish(who===admin?tv:personal,who===admin?"default":"personal");
  await open(page,"preview");
  await page.getByLabel("搜索订阅线路").fill("合成直播");
  for (const [kind,type] of [["subscription_lines","XML"],["live","直播"]]) {
    await page.getByLabel("订阅分类").selectOption(kind);
    const result=page.getByRole("row").filter({hasText:"合成直播"});
    assert.equal(await result.count(),1);
    assert.equal(await result.getByRole("cell").nth(4).innerText(),type);
  }
  console.log("PASS Edge "+(who===admin?"admin":"VIP")+" VOD/live list membership, totals, selection, ownership and preview");
}

async function browserChecks({feedId,orphanId}) {
  await seedLists(feedId);
  const {chromium}=await import("playwright-core");
  const browser=await chromium.launch({channel:process.env.CLOUDTV_BROWSER_CHANNEL||"msedge",headless:true});
  const errors=[];
  try {
    const page=await browser.newPage({viewport:{width:1360,height:850}});
    page.setDefaultTimeout(7500);
    page.on("pageerror",e=>errors.push(e.message));
    await page.route("**/*",route=>{
      const url=new URL(route.request().url());
      if (url.origin===root.origin) return route.continue();
      unexpected.push(url.origin);
      return route.abort();
    });
    await page.goto(root.href);
    async function login(username) {
      await page.getByLabel(/^用户名/).fill(username);
      await page.getByLabel(/^密码/).fill(password);
      await page.locator('[data-action="login"]').click();
      await page.getByRole("heading",{name:"影视站",exact:true}).first().waitFor();
    }
    await login("owner");
    await checkMediaLists(page,admin);
    await open(page,"sites");
    for (const category of ["sites","subscription_lines","custom_lines","live"]) {
      if(category==="custom_lines")await page.setViewportSize({width:390,height:820});
      if(category!=="sites")await open(page,category);
      const id="scroll-"+category+"-36";
      const filter=page.getByRole("searchbox").first();
      await filter.fill("滚动测试");
      const chosen=row(page,id).getByRole("checkbox");
      await chosen.check();
      if(category==="sites")await stableSwitch(page,id,"enable","admin/defaults",true);
      await stableSwitch(page,id,"enable","admin/defaults");
      assert.equal(find((await catalog()).items,id).enabled,false);
      await stableSwitch(page,id,"enable","admin/defaults");
      assert.equal(find((await catalog()).items,id).enabled,true);
      assert.equal(await filter.inputValue(),"滚动测试");
      assert.ok(await chosen.isChecked(),"selection survives both switches");
    }
    console.log("PASS Edge desktop and narrow list switches preserve view, table scroll, row geometry, selection and filter");

    await page.setViewportSize({width:1360,height:850});
    const removed="scroll-custom_lines-8",stream="scroll-live-14";
    for(const [category,id] of [["custom_lines",removed],["live",stream]]) {
      await open(page,category);
      const selected=row(page,id);
      await selected.getByRole("button",{name:/ 更多操作$/}).click();
      const recycle=selected.locator('[data-action="recycle"]');
      assert.equal(await recycle.innerText(),"移入回收站");
      await recycle.click();
      await confirm(page,"admin/custom-lines/"+id,"DELETE");
      await row(page,id).waitFor({state:"detached"});
    }
    await open(page,"recycle-bin");
    await archived(page,orphanId).waitFor();
    const search=page.getByLabel("搜索回收站"),type=page.getByLabel("筛选类型"),source=page.getByLabel("筛选来源");
    await search.fill("滚动测试");
    await type.selectOption("live");
    await source.selectOption("custom_lines");
    await archived(page,stream).waitFor();
    assert.equal(await page.locator("[data-recycle-id]").count(),1);
    await archived(page,stream).locator('[data-action="restore"]').click();
    await dialog(page).getByText(/还原到直播源/).waitFor();
    await confirm(page,urlFor(stream)+"/restore","POST");
    await archived(page,stream).waitFor({state:"detached"});
    assert.equal(find((await catalog()).items,stream).live,true);

    await type.selectOption("vod");
    const purge=archived(page,removed).locator('[data-action="purge"]');
    await purge.click();
    await dialog(page).getByRole("button",{name:"取消",exact:true}).click();
    assert.ok((await bin()).some(x=>x.id===removed),"cancel leaves the item recoverable");
    await purge.click();
    await confirm(page,urlFor(removed),"DELETE");
    await archived(page,removed).waitFor({state:"detached"});

    await source.selectOption("subscription_lines");
    await search.fill("");
    await archived(page,orphanId).locator('[data-action="restore"]').click();
    const convert=dialog(page).locator('[data-action="as-custom"]');
    assert.ok(await convert.isChecked()&&await convert.isDisabled(),"missing source requires conversion");
    await confirm(page,urlFor(orphanId)+"/restore","POST");
    assert.equal(find((await catalog()).items,orphanId).category,"custom_lines");
    assert.deepEqual(await bin(),[]);
    console.log("PASS Edge recycle filters, restore live, cancel/confirm purge and mandatory custom recovery");

    await page.getByRole("button",{name:"账户菜单",exact:true}).click();
    await page.getByRole("button",{name:"退出登录",exact:true}).click();
    await login("personal");
    await checkMediaLists(page,vip);
    assert.equal(await page.locator('[data-page="recycle-bin"]').count(),0);
    await open(page,"subscription_lines");
    const id="scroll-subscription_lines-32";
    await stableSwitch(page,id,"follow","me/follow");
    await stableSwitch(page,id,"enable","me/selections",true);
    await stableSwitch(page,id,"enable","me/selections");
    const item=find((await catalog(vip)).items,id);
    assert.deepEqual([item.following,item.enabled],[false,false]);
    assert.equal(find((await catalog()).items,id).enabled,true);
    await rapidVipSwitches(page,"follow");
    await rapidVipSwitches(page,"enable");
    console.log("PASS Edge VIP rapid clicks serialize both rows and coalesce repeats for follow and enable");
    assert.deepEqual(errors,[]);
    if(flashes.size)assert.fail("Controls changed or remounted during a list update:\n"+
      [...flashes].map(([issue,cases])=>issue+" ("+[...cases].join(", ")+")").join("\n"));
    console.log("PASS Edge admin and VIP success/conflict keep unrelated controls and tables stable during save and reload");
    console.log("PASS Edge VIP switches preserve list position, hide admin recycle and isolate member overrides");
  } finally {await browser.close();}
}

try {
  await initialize();
  const state=await exerciseApi();
  await checkMediaTypes(state.feedId);
  if(process.argv.includes("--browser"))await browserChecks(state);
  assert.deepEqual(unexpected,[],"fixture never reaches external sites");
  console.log("PASS recycle and selection integration, "+requests+" isolated requests");
} finally {await fixture.dispose();}
