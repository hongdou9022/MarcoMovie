import { Miniflare } from "miniflare";
import { build } from "esbuild";
import { readFile, readdir } from "node:fs/promises";
import { randomBytes } from "node:crypto";
import assert from "node:assert/strict";
import { resolve, relative } from "node:path";

const bundle = (await build({
  entryPoints:["worker/src/index.ts"], write:false, bundle:true, format:"esm",
  platform:"browser", external:["cloudflare:workers"]
})).outputFiles[0].text;
const bootstrap = randomBytes(32).toString("hex");
const pw = "fixture-" + randomBytes(10).toString("hex");
const site = {name:"点播样本",type:1,api:"https://media.example.invalid/api"};
const live = {name:"纪录频道", url:"https://media.example.invalid/news.m3u",epg:"https://media.example.invalid/guide.xml"};
let upstream = {sites:[site],lives:[{name:"卫视",url:"./public.txt"},{name:"凭证",url:"./bad?secret=1"}]};
const assets = resolve("dist/admin");
const mf = new Miniflare({
  modules:true,script:bundle,compatibilityDate:"2025-11-01",
  d1Databases:["DB"],r2Buckets:["SNAPSHOTS"],
  durableObjects:{PUBLISHER:{className:"PublishCoordinator",useSQLite:true}},
  queueProducers:{JOBS:"media-qa"},queueConsumers:{"media-qa":{maxBatchSize:1,maxBatchTimeout:0}},
  bindings:{STAGE:"local",BOOTSTRAP_SECRET:bootstrap,CATALOG_KEY:randomBytes(32).toString("base64"),METADATA_KEY:randomBytes(32).toString("base64")},
  outboundService:async req=>new URL(req.url).hostname==="feed.example.invalid"?Response.json(upstream):new Response(null,{status:403}),
  serviceBindings:{ASSETS:async req=>{
    const file=resolve(assets,"."+new URL(req.url).pathname);
    if(relative(assets,file).startsWith(".."))return new Response(null,{status:404});
    try{return new Response(await readFile(file),{headers:{"Content-Type":file.endsWith(".js")?"text/javascript":file.endsWith(".css")?"text/css":"text/html"}})}
    catch{return new Response(null,{status:404})}
  }}
});
const root = await mf.ready;
const db = await mf.getD1Database("DB");
let checks=0;
async function api(path,auth,body,method=body===undefined?"GET":"POST",expect=200,extra={}){
  const res=await mf.dispatchFetch(new URL(path.startsWith("/")?path:"/api/v2/"+path,root),{
    method,headers:{...(typeof auth==="string"?{Authorization:"Bearer "+auth}:auth),
      ...(body===undefined?{}:{"Content-Type":"application/json"}),...extra},
    body:body===undefined?undefined:JSON.stringify(body)});
  const raw=await res.text();
  let data;try{data=JSON.parse(raw)}catch{data={}}
  assert.equal(res.status,expect,method+" "+path.split("/")[0]+" returned "+res.status+" "+(data.error||""));
  checks++;
  return {data,headers:res.headers,raw};
}
const login=async (username,clientKind)=> (await api("auth/login",null,{username,password:pw,clientKind,installationId:username+"-"+clientKind})).data;
async function web(username){
  const r=await api("auth/login",{Origin:root.origin},{username,password:pw});
  return {Origin:root.origin,Cookie:r.headers.getSetCookie().map(c=>c.split(";")[0]).join("; "),"X-CSRF-Token":r.data.csrf};
}
async function published(who) {
  await api("me/subscription/generate",who,{});
  return (await api("me/subscription/config",who)).data;
}
async function waitRun(id,admin){
  for(let i=0;i<80;i++){
    const r=(await api("admin/runs/"+id,admin)).data;
    if(r.status==="success")return;
    if(r.status==="failed")throw Error(r.error||"feed failed");
    await new Promise(resolve=>setTimeout(resolve,100));
  }
  throw Error("feed did not finish");
}
try{
  for(const name of (await readdir("migrations")).filter(n=>n.endsWith(".sql")).sort()){
    const sql=await readFile("migrations/"+name,"utf8");
    await db.exec(sql.split(/\r?\n/).filter(x=>x.trim()&&!x.trim().startsWith("--")).join("\n"));
  }
  await api("bootstrap",bootstrap,{username:"owner",password:pw},"POST",201);
  const admin=await web("owner"),phone=(await login("owner","android_phone")).accessToken;
  const tv=(await login("owner","android_tv")).accessToken;
  await api("admin/users",admin,{username:"viewer",role:"vip",password:pw},"POST",201);
  const viewer=await web("viewer"),pad=(await login("viewer","android_pad")).accessToken;
  await api("admin/custom-lines",viewer,{live},"POST",403);
  for(const extra of [{url:"file:///file"},{url:"https://example.invalid/path?token=x"},{headers:{a:1}},{api:"csp_Unknown"},{name:"  "},{ua:"bad\nua"},{url:"https://u:p@media.example.invalid/a"}]){
    await api("admin/custom-lines",admin,{live:{...live,...extra}},"POST",400);
  }
  const id=(await api("admin/custom-lines",admin,{live,ordinal:100})).data.id;
  await api("admin/custom-lines/"+id,admin,{site},"PATCH",409);
  let config=await published(phone);
  assert.deepEqual(config,{sites:[],lives:[{...live,key:"ct_"+id}],parses:[]});
  let response=await api("me/subscription/config",tv);
  assert.deepEqual(config,response.data);
  await api("me/subscription/config",tv,undefined,"GET",304,{"If-None-Match":response.headers.get("etag")});
  const initial=(await api("catalog",viewer)).data;
  assert.equal(initial.items.find(i=>i.id===id).live,true);
  assert.equal(JSON.stringify(initial).includes(live.url),false);
  await api("me/follow",viewer,{category:"custom_lines",scope:"item",itemId:id,follow:false,modeRevision:initial.modeRevision},"PUT");
  const modeRevision=(await api("catalog",viewer)).data.modeRevision;
  await api("me/selections",viewer,{items:[{category:"custom_lines",itemId:id,enabled:false}],modeRevision},"PATCH");
  assert.deepEqual((await published(pad)).lives,[]);
  assert.equal((await published(phone)).lives.length,1);
  const feed=(await api("admin/feeds",admin,{name:"测试源",url:"https://feed.example.invalid/folder/config.json"})).data;
  await waitRun(feed.runId,admin);
  config=await published(tv);
  assert.equal(config.sites.length,1);
  assert.deepEqual(config.lives.map(l=>l.name),["卫视","纪录频道"]);
  assert.equal(config.lives[0].url,"https://feed.example.invalid/folder/public.txt");
  assert.equal((await published(pad)).lives.length,1);
  const snapshot=(await api("me/subscription/config",tv)).headers.get("etag");
  await api("admin/custom-lines/"+id,admin,{live:{...live,name:"纪录片"},enabled:false},"PATCH");
  config=await published(phone);
  assert.equal(config.lives.length,1);
  await api("me/subscription/config",tv,undefined,"GET",200,{"If-None-Match":snapshot});
  upstream={lives:[{name:"卫视",url:"./public.txt"}]};
  await waitRun((await api("admin/feeds/"+feed.id+"/refresh",admin,{},"POST",202)).data.runId,admin);
  const only=await published(phone);
  assert.equal(only.sites.length,0);
  assert.deepEqual(only.lives,config.lives);
  await api("admin/custom-lines/"+id,admin,{},"DELETE");
  console.log("PASS live catalog subscriptions, expiry, selection, relative addresses and device responses");
  const media="me/media-settings",device=media+"/device";
  const secret=randomBytes(16).toString("hex"),otherSecret=randomBytes(16).toString("hex");
  const assertPrivate=(res)=>{
    for (const value of [secret,otherSecret])assert.equal(res.raw.includes(value),false,"credential leak");
  };
  const ratingFlags={managed:true,douban:true,tmdb:true,mdblist:true,rotten:false};
  const starting=(await api(media,admin)).data;
  assert.equal(starting.revision,0);
  assert.equal(starting.tmdb.mode,"local");
  await api(device,null,undefined,"GET",401);
  await api(device,admin,undefined,"GET",403);
  await api(media,tv,undefined,"GET",403);
  await api(media,phone,{revision:0,tmdb:{mode:"disabled"}},"PATCH",403);
  await api(media,{...admin,"X-CSRF-Token":""},{revision:0,tmdb:{mode:"disabled"}},"PATCH",403);
  const draft={revision:0,tmdb:{mode:"enabled",apiKey:secret,language:"zh-TW",apiProxy:"https://proxy.example.invalid/api/"},
    mdblist:{mode:"enabled",apiKey:otherSecret},ratings:ratingFlags};
  for(const part of [{tmdb:{mode:"enabled"}},{tmdb:{mode:"enabled",apiKey:secret,apiProxy:"http://unsafe.invalid"}},
     {tmdb:{mode:"enabled",apiKey:secret,language:"unknown"}},{bili:{mode:"enabled"}},
     {ratings:{...ratingFlags,douban:"on"}},{user_id:"another"},{mdblist:{mode:"enabled",apiKey:"abc\\n"}}]){
    assertPrivate(await api(media,admin,{...draft,...part},"PATCH",400));
  }
  const saved=await api(media,admin,draft,"PATCH");
  assertPrivate(saved);
  assert.equal(saved.data.tmdb.configured,true);
  assertPrivate(await api(media,admin));assertPrivate(await api(media,viewer));
  assertPrivate(await api(media,admin,draft,"PATCH",409));
  const appProfile=await api(device,phone);
  assert.equal(appProfile.data.tmdb.apiKey,secret);
  assert.equal(appProfile.data.tmdb.apiProxy,"https://proxy.example.invalid/api");
  assert.equal(appProfile.data.mdblist.apiKey,otherSecret);
  assert.equal(appProfile.headers.get("Cache-Control"),"private, no-store");
  assert.deepEqual(appProfile.data.ratings,ratingFlags);
  const tvSettings=(await api(device,tv)).data;
  assert.equal(tvSettings.tmdb.apiKey,secret);
  assert.equal(Object.hasOwn(tvSettings,"mdblist"),false);
  await api(device,phone,undefined,"GET",304,{"If-None-Match":appProfile.headers.get("etag")});
  assertPrivate(await api(device,pad));
  assertPrivate(await api("catalog",admin));
  await published(phone);
  assertPrivate(await api("me/subscription/config",phone));
  const link=(await api("me/subscription/rotate",admin,{})).data.url;
  assertPrivate(await api(new URL(link).pathname,null));
  const dbRows=await db.prepare("SELECT * FROM account_media_settings").all();
  assertPrivate({raw:JSON.stringify(dbRows.results)});
  assert.equal(dbRows.results.length,1);
  await api(media,admin,{revision:1,tmdb:{mode:"enabled",apiProxy:"https://changed.example.invalid"}},"PATCH",400);
  const patch={revision:1,mdblist:{mode:"disabled",apiKey:null}};
  assert.equal((await api(media,admin,patch,"PATCH")).data.mdblist.configured,false);
  const after=(await api(device,phone,undefined,"GET",200,{"If-None-Match":appProfile.headers.get("etag")})).data;
  assert.equal(after.tmdb.apiKey,secret);
  assert.deepEqual(after.mdblist,{mode:"disabled"});
  await api(media,admin,{revision:2,tmdb:{mode:"local"}},"PATCH");
  assertPrivate(await api(device,tv));
  assert.equal((await api(device,tv)).data.tmdb.mode,"local");
  assert.equal((await api(media,admin)).data.tmdb.configured,false);
  await api(media,viewer,draft,"PATCH");
  assert.equal((await api(device,pad)).data.mdblist.apiKey,otherSecret);
  assertPrivate(await api(device,phone));
  const current=(await api("me",pad)).data;
  await api("me/devices/"+current.deviceId,viewer,{},"DELETE");
  await api(device,pad,undefined,"GET",401);
  console.log("PASS masked Web reads, device scope, reset, wrong account, encrypted storage and revocation");
  if(process.argv.includes("--browser")) {
    const { chromium }=await import("playwright-core");
    const browser=await chromium.launch({channel:"msedge",headless:true});
    try {
      const page=await browser.newPage({viewport:{width:1366,height:900}});
      page.setDefaultTimeout(7000);
      const errors=[];
      page.on("pageerror",e=>errors.push(e.name));
      const nav=key=>page.locator('[data-page="'+key+'"]').click();
      const click=(name,target=page)=>target.getByRole("button",{name,exact:true}).click();
      const dialog=page.getByRole("dialog");
      const save=async()=>{
        await click("保存",dialog);
        await dialog.waitFor({state:"hidden"});
      };
      await page.goto(root.href);
      await page.getByLabel("用户名",{exact:true}).fill("owner");
      await page.locator('[autocomplete="current-password"]').fill(pw);
      await page.locator('[data-action="login"]').click();
      await nav("live");
      await click("新增直播源");
      await dialog.getByLabel("名称",{exact:true}).fill("夜间电影");
      await dialog.getByLabel("直播列表地址").fill(live.url);
      await save();
      await click("编辑",page.getByRole("row").filter({hasText:"夜间电影"}));
      assert.equal(await dialog.getByLabel("直播列表地址").inputValue(),live.url);
      await dialog.getByLabel("名称",{exact:true}).fill("自然探索");
      await save();
      const data=await published(phone);
      assert.ok(data.lives.some(v=>v.name==="自然探索"&&v.url===live.url));
      await nav("preview");
      await page.getByRole("row").filter({hasText:"自然探索"}).first().waitFor();
      await nav("metadata");
      await click("配置 TMDB");
      await dialog.getByLabel("使用方式").selectOption("enabled");
      await dialog.getByLabel("TMDB API Key 或 v4 Token").fill(secret);
      await dialog.getByLabel("资料语言").selectOption("zh-TW");
      await save();
      const active=(await api(device,tv)).data;
      assert.equal(active.tmdb.language,"zh-TW");
      assert.ok(active.tmdb.apiKey===secret);
      await page.setViewportSize({width:390,height:844});
      await click("配置 TMDB");
      assert.equal(await dialog.locator('input[type=password]').inputValue(),"");
      await click("取消",dialog);
      await click("配置 MDBList");
      await dialog.getByLabel("使用方式").selectOption("enabled");
      await dialog.getByLabel("MDBList API Key").fill(otherSecret);
      await save();
      await click("配置详情页评分");
      await dialog.getByLabel("使用网站配置").check();
      await dialog.getByLabel("豆瓣").uncheck();
      await save();
      const updated=(await api(device,phone)).data;
      assert.ok(updated.mdblist.apiKey===otherSecret);
      assert.equal(updated.ratings.douban,false);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1),false);
      assertPrivate({raw:await page.content()});
      assertPrivate({raw:await page.evaluate(()=>JSON.stringify([localStorage,sessionStorage]))});
      assert.deepEqual(errors,[]);
      console.log("PASS browser live add, edit, preview, metadata, ratings and private fields");
    } finally {await browser.close()}
  }
  console.log("PASS managed media, "+checks+" HTTP checks");
}finally{await mf.dispose()}
