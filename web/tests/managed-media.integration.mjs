import { checkRoles } from "./account-roles.mjs";
import { provider, checkQr, checkQrBrowser, checkUcTv } from "./drive-qr-fixtures.mjs";
import { Miniflare } from "miniflare";
import { build } from "esbuild";
import { readFile, readdir } from "node:fs/promises";
import { randomBytes } from "node:crypto";
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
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
  d1Databases:["DB"],
  durableObjects:{PUBLISHER:{className:"PublishCoordinator",useSQLite:true}},
  queueProducers:{JOBS:"media-qa"},queueConsumers:{"media-qa":{maxBatchSize:1,maxBatchTimeout:0}},
  bindings:{STAGE:"local",UC_TV_CLIENT_ID:"fixture-tv",UC_TV_SIGN_KEY:"test-qr-sign",BOOTSTRAP_SECRET:bootstrap,DRIVE_KEY:randomBytes(32).toString("base64"),CATALOG_KEY:randomBytes(32).toString("base64"),METADATA_KEY:randomBytes(32).toString("base64")},
  outboundService:async req=>new URL(req.url).hostname==="feed.example.invalid"?Response.json(upstream):provider(req),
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
const loginMinutes=[];
async function api(path,auth,body,method=body===undefined?"GET":"POST",expect=200,extra={}){
  const res=await mf.dispatchFetch(new URL(path.startsWith("/")?path:"/api/v2/"+path,root),{
    method,headers:{...(typeof auth==="string"?{Authorization:"Bearer "+auth}:auth),
      ...(body===undefined?{}:{"Content-Type":"application/json"}),...extra},
    body:body===undefined?undefined:JSON.stringify(body)});
  if(path==="auth/login") loginMinutes.push(Math.floor(Date.now()/60000));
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
  const admin=await web("owner");
  await api("admin/users",admin,{username:"primary",role:"vip",password:pw},"POST",201);
  const member=await web("primary"),phone=(await login("primary","android_phone")).accessToken;
  const tv=(await login("primary","android_tv")).accessToken;
  await api("admin/users",admin,{username:"viewer",role:"vip",password:pw},"POST",201);
  const viewer=await web("viewer"),pad=(await login("viewer","android_pad")).accessToken;
  const iphone=await checkRoles({api,db,login,pw,admin,member,viewer,phone});
  const desktop = await login("primary","windows");
  const win = desktop.accessToken;
  const schedule = "me/series-schedule";
  const item = { title:"桌面追剧", days:65, year:"2026" };
  const match = revision => ({"If-Match":JSON.stringify(String(revision))});
  await api(schedule,member,undefined,"GET",403);
  await api(schedule,win,{items:[item]},"PATCH",428);
  await api(schedule,win,{items:[item]},"PATCH",200,match(0));
  assert.deepEqual((await api(schedule,phone)).data,{revision:1,items:[item]});
  assert.deepEqual((await api(schedule,pad)).data.items,[]);
  await api(schedule,phone,{items:[]},"PATCH",200,match(1));
  await api(schedule,win,{items:[item]},"PATCH",412,match(1));
  assert.deepEqual((await api(schedule,win)).data,{revision:2,items:[]});
  await api(schedule,win,undefined,"GET",304,{"If-None-Match":'"2"'});
  console.log("PASS Windows account schedule, phone edits, owner isolation and stale revisions");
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
  const readToken="eyJ"+randomBytes(24).toString("base64url")+"."+randomBytes(32).toString("base64url")+".fixture";
  const assertPrivate=(res)=>{
    for (const value of [secret,otherSecret,readToken])assert.equal(res.raw.includes(value),false,"credential leak");
  };
  // Never include a credential-bearing response in an assertion failure.
  const sameProfile=(actual,expected)=>assert.ok(isDeepStrictEqual(actual,expected),"device media profile mismatch");
  // Send the real header over the fixture's loopback listener (Worker or Go).
  const mediaHttp=async (auth,version,tag,status=200)=>{
    const headers=typeof auth==="string"?{Authorization:"Bearer "+auth}:{...auth};
    if(version!==undefined)headers["X-CloudTV-Media"]=version;
    if(tag)headers["If-None-Match"]=tag;
    const res=await fetch(new URL("/api/v2/"+device,root),{headers,redirect:"error"});
    assert.equal(res.status,status,"media settings HTTP status");
    assert.equal(res.headers.get("cache-control"),"private, no-store");
    const raw=await res.text();
    checks++;
    if(status>=400){assertPrivate({raw});return;}
    assert.ok(res.headers.get("etag"));
    if(auth===tv)assert.match(res.headers.get("vary")||"",/\bx-cloudtv-media\b/i);
    if(status===304){
      assert.equal(res.headers.get("etag"),tag);
      assert.equal(raw.length,0);
      return;
    }
    return {data:JSON.parse(raw),tag:res.headers.get("etag")};
  };
  const ratingFlags={managed:true,douban:true,tmdb:true,mdblist:true,rotten:false};
  // A legacy member row must never supply a device, even with no site settings.
  const ownerId=(await api("me",admin)).data.id;
  const oldMember=(await api("me",viewer)).data.id;
  await db.prepare("INSERT INTO account_media_settings VALUES(?,1,'ignored-old-profile',1)").bind(oldMember).run();
  await api(media,member,undefined,"GET",403);
  await api(media,viewer,{revision:1,tmdb:{mode:"disabled",apiKey:null}},"PATCH",403);
  assert.equal((await api(device,pad)).data.revision,0);
  const starting=(await api(media,admin)).data;
  assert.equal(starting.revision,0);
  assert.equal(starting.tmdb.mode,"disabled");
  assert.equal(starting.ratings.managed,true);
  const oldTag=await api(device,phone,undefined,"GET",200,{"If-None-Match":'"media-1-android_phone-0"'});
  assert.equal(oldTag.data.ratings.managed,true);
  assert.deepEqual(oldTag.data.mdblist,{mode:"disabled"});
  const emptyTv=await mediaHttp(tv,"2");
  sameProfile(emptyTv.data,oldTag.data);
  await api(media,admin,{revision:0,tmdb:{mode:"local"}},"PATCH",400);
  await api(media,admin,{revision:0,ratings:{...ratingFlags,managed:false}},"PATCH",400);
  await api(device,null,undefined,"GET",401);
  await api(device,member,undefined,"GET",403);
  await api(device,admin,undefined,"GET",403);
  await api(media,tv,undefined,"GET",403);
  await api(media,phone,{revision:0,tmdb:{mode:"disabled"}},"PATCH",403);
  await api(media,{...admin,"X-CSRF-Token":""},{revision:0,tmdb:{mode:"disabled"}},"PATCH",403);
  const imageProxy="https://例.example.invalid/封面/t/p";
  const draft={revision:0,tmdb:{mode:"enabled",apiKey:secret,language:"zh-TW",apiProxy:"https://proxy.example.invalid/api/",imageProxy},
    mdblist:{mode:"enabled",apiKey:otherSecret},ratings:ratingFlags};
  // A single bad TMDB address makes the Android client reject both providers.
  for(const address of ["https://bad_host.example.invalid","https://api..example.invalid",
      "https://proxy.example.invalid:65536","https://proxy.example.invalid/[q]",
      "https://proxy.example.invalid/%zz","https://proxy.example.invalid/|",
      "https://proxy.example.invalid/"+"片".repeat(112)]){
    for(const field of ["apiProxy","imageProxy"]){
      const invalid=await api(media,admin,{...draft,tmdb:{...draft.tmdb,[field]:address}},"PATCH",400);
      assert.equal(invalid.data.error,"invalid_metadata_proxy");
      assertPrivate(invalid);
    }
  }
  for(const part of [{tmdb:{mode:"enabled"}},{tmdb:{mode:"enabled",apiKey:secret,apiProxy:"http://unsafe.invalid"}},
     {tmdb:{mode:"enabled",apiKey:secret,language:"unknown"}},{bili:{mode:"enabled"}},
     {ratings:{...ratingFlags,douban:"on"}},{user_id:"another"},{mdblist:{mode:"enabled",apiKey:"abc\\n"}}]){
    assertPrivate(await api(media,admin,{...draft,...part},"PATCH",400));
  }
  const saved=await api(media,admin,draft,"PATCH");
  assertPrivate(saved);
  assert.equal(saved.data.tmdb.configured,true);
  assertPrivate(await api(media,admin));assertPrivate(await api(media,viewer,undefined,"GET",403));
  assertPrivate(await api(media,admin,draft,"PATCH",409));
  const appProfile=await api(device,phone);
  const apple=[iphone,(await login("primary","ios_pad")).accessToken];
  for(const token of apple){
    const profile=await api(device,token,undefined,"GET",200,{"If-None-Match":appProfile.headers.get("etag")});
    sameProfile(profile.data,appProfile.data);
    await api(device,token,undefined,"GET",304,{"If-None-Match":profile.headers.get("etag")});
    await api(media,token,undefined,"GET",403);
  }
  assert.ok(appProfile.data.tmdb.apiKey===secret);
  assert.equal(appProfile.data.tmdb.apiProxy,"https://proxy.example.invalid/api");
  assert.equal(appProfile.data.tmdb.imageProxy,new URL(imageProxy).href);
  assert.ok(appProfile.data.mdblist.apiKey===otherSecret);
  assert.equal(appProfile.headers.get("Cache-Control"),"private, no-store");
  assert.deepEqual(appProfile.data.ratings,ratingFlags);
  const winMedia=await api(device,win);
  sameProfile(winMedia.data,appProfile.data);
  assert.notEqual(winMedia.headers.get("etag"),appProfile.headers.get("etag"));
  await api(device,win,undefined,"GET",304,{"If-None-Match":winMedia.headers.get("etag")});
  await api(media,win,undefined,"GET",403);
  const legacy=await mediaHttp(tv);
  sameProfile(legacy.data,{schemaVersion:1,revision:1,tmdb:appProfile.data.tmdb});
  const full=await mediaHttp(tv,"2",legacy.tag);
  sameProfile(full.data,appProfile.data);
  assert.notEqual(full.tag,emptyTv.tag);
  assert.notEqual(full.tag,legacy.tag);
  assert.notEqual(full.tag,appProfile.headers.get("etag"));
  await mediaHttp(tv,"2",full.tag,304);
  for(const version of [undefined,"1","02","2, 1","3"]){
    const fallback=await mediaHttp(tv,version,full.tag);
    sameProfile(fallback.data,legacy.data);
    assert.equal(fallback.tag,legacy.tag);
    await mediaHttp(tv,version,legacy.tag,304);
  }
  await mediaHttp(phone,"2",appProfile.headers.get("etag"),304);
  await mediaHttp(null,"2",full.tag,401);
  await mediaHttp(member,"2",full.tag,403);
  await mediaHttp(admin,"2",full.tag,403);
  await api(device,phone,undefined,"GET",304,{"If-None-Match":appProfile.headers.get("etag")});
  assert.match(appProfile.headers.get("etag"),/^"media-3-/);
  const staleEtag=appProfile.headers.get("etag").replace("media-3-","media-2-");
  sameProfile((await api(device,phone,undefined,"GET",200,{"If-None-Match":staleEtag})).data,appProfile.data);
  const padProfile=await api(device,pad);
  sameProfile(padProfile.data,appProfile.data);
  const secondPhone=(await login("viewer","android_phone")).accessToken;
  const secondProfile=await api(device,secondPhone,undefined,"GET",200,{"If-None-Match":appProfile.headers.get("etag")});
  sameProfile(secondProfile.data,appProfile.data);
  assert.notEqual(secondProfile.headers.get("etag"),appProfile.headers.get("etag"));
  assertPrivate(await api("catalog",member));
  await published(phone);
  assertPrivate(await api("me/subscription/config",phone));
  const link=(await api("me/subscription/rotate",member,{})).data.url;
  assertPrivate(await api(new URL(link).pathname,null));
  const dbRows=await db.prepare("SELECT * FROM account_media_settings").all();
  assertPrivate({raw:JSON.stringify(dbRows.results)});
  assert.equal(dbRows.results.length,2);
  assert.equal(dbRows.results.find(r=>r.user_id===oldMember).ciphertext,"ignored-old-profile");
  assert.ok(dbRows.results.some(r=>r.user_id===ownerId));
  await api(media,admin,{revision:1,tmdb:{mode:"enabled",apiProxy:"https://changed.example.invalid"}},"PATCH",400);
  const patch={revision:1,mdblist:{mode:"disabled",apiKey:null}};
  assert.equal((await api(media,admin,patch,"PATCH")).data.mdblist.configured,false);
  const after=(await api(device,phone,undefined,"GET",200,{"If-None-Match":appProfile.headers.get("etag")})).data;
  assert.ok(after.tmdb.apiKey===secret);
  sameProfile(after.mdblist,{mode:"disabled"});
  const tvAfter=await mediaHttp(tv,"2",full.tag);
  sameProfile(tvAfter.data,after);
  await api(media,admin,{revision:2,tmdb:{mode:"disabled"}},"PATCH",400);
  await api(media,admin,{revision:2,tmdb:{mode:"disabled",apiKey:null}},"PATCH");
  assertPrivate(await api(device,tv));
  assert.equal((await api(device,tv)).data.tmdb.mode,"disabled");
  assert.equal((await api(media,admin)).data.tmdb.configured,false);
  await api(media,viewer,draft,"PATCH",403);
  const cleared=await api(device,pad,undefined,"GET",200,{"If-None-Match":padProfile.headers.get("etag")});
  assert.deepEqual(cleared.data.tmdb,{mode:"disabled"});
  assert.deepEqual(cleared.data.mdblist,{mode:"disabled"});
  assertPrivate(cleared);
  assert.deepEqual((await api(device,win)).data,cleared.data);
  const tvCleared=await mediaHttp(tv,"2",tvAfter.tag);
  sameProfile(tvCleared.data,cleared.data);
  await mediaHttp(tv,"2",tvCleared.tag,304);
  console.log("PASS TV media opt-in, legacy fallback, private ETag isolation and credential removal over HTTP");
  console.log("PASS site metadata inheritance, legacy rows ignored, member edits denied and cache refresh");
  assertPrivate(await api(device,phone));
  const drives="me/drive-settings",driveDevice=drives+"/device";
  const first=await api(drives,member);
  assert.equal(first.data.revision,0);
  assert.equal(Object.keys(first.data.drives).length,11);
  assert.ok(Object.values(first.data.drives).every(d=>d.configured===false));
  const seed=randomBytes(24).toString("hex"),second=randomBytes(20).toString("hex");
  const protectedOutput=res=>{for(const s of [seed,second])assert.equal(res.raw.includes(s),false,"drive credential leak")};
  const credentials={
    quark:"__puus="+seed,uc:"__pus="+seed,baidu:"BDUSS="+seed,ali:seed,
    uc_tv:JSON.stringify({refresh_token:seed,device_id:"sample-device"}),
    "115":"UID="+seed,"189":JSON.stringify({token:seed}),"139":"ssoCookie="+seed,
    "123":JSON.stringify({accessToken:seed}),thunder:"session="+seed,pikpak:seed
  };
  const draftDrives={revision:0,drives:credentials};
  await api(drives,null,undefined,"GET",401);
  await api(drives,phone,undefined,"GET",403);
  await api(drives,tv,draftDrives,"PATCH",403);
  await api(driveDevice,member,undefined,"GET",403);
  await api(drives,{...member,"X-CSRF-Token":""},draftDrives,"PATCH",403);
  for(const changes of [null,[],{},{"__proto__":null},JSON.parse('{"__proto__":"blocked"}'),
    {other:seed},{quark:"BDUSS="+seed},{ali:"short"},{baidu:"BDUSS=x"},
    {uc:"__pus="+seed+"\nInjected: bad"},{uc_tv:"__puus="+seed},{uc_tv:'{"refresh_token":"short"}'},
    {"115":"user@example.invalid:example"},{thunder:"password="+seed},{"139":false},
    {"123":"https://example.invalid/"},{"189":"A".repeat(8193)},{pikpak:"Cookie: /local/path"}]) {
    protectedOutput(await api(drives,member,{revision:0,drives:changes},"PATCH",400));
  }
  await api(drives,member,{...draftDrives,user_id:"viewer"},"PATCH",400);
  const stored=await api(drives,member,draftDrives,"PATCH");
  protectedOutput(stored);
  assert.ok(Object.values(stored.data.drives).every(x=>x.configured===true));
  assert.equal(stored.headers.get("cache-control"),"private, no-store");
  protectedOutput(await api(drives,member));protectedOutput(await api(drives,viewer));
  protectedOutput(await api(drives,member,draftDrives,"PATCH",409));
  const direct=await api(driveDevice,phone);
  for(const token of apple){
    const same=await api(driveDevice,token);
    assert.deepEqual(same.data,direct.data);
    await api(driveDevice,token,undefined,"GET",304,{"If-None-Match":same.headers.get("etag")});
    await api(drives,token,undefined,"GET",403);
  }
  const isolated=(await login("viewer","ios_pad")).accessToken;
  assert.deepEqual((await api(driveDevice,isolated)).data.drives,{});
  assert.equal(direct.headers.get("cache-control"),"private, no-store");
  assert.deepEqual(direct.data,{schemaVersion:1,revision:1,drives:credentials});
  assert.deepEqual((await api(driveDevice,tv)).data,direct.data);
  const winDrives=await api(driveDevice,win);
  assert.deepEqual(winDrives.data,direct.data);
  assert.equal(winDrives.headers.get("cache-control"),"private, no-store");
  assert.notEqual(winDrives.headers.get("etag"),direct.headers.get("etag"));
  await api(drives,win,draftDrives,"PATCH",403);
  const conditional={"If-None-Match":direct.headers.get("etag")};
  await api(driveDevice,phone,undefined,"GET",304,conditional);
  const next=await api(drives,viewer,{revision:0,drives:{quark:"__pus="+second}},"PATCH");
  protectedOutput(next);
  const otherAccount=await api(driveDevice,pad,undefined,"GET",200,conditional);
  assert.deepEqual(otherAccount.data.drives,{quark:"__pus="+second});
  protectedOutput(await api("me/settings/bootstrap",phone,{fields:{danmuEnabled:true}}));
  for(const pair of [[device,phone],[media,admin],["catalog",member],["me/subscription/config",phone],
    [new URL(link).pathname,null],["me/settings/android_phone",phone]])
      protectedOutput(await api(...pair));
  const vault=(await db.prepare("SELECT * FROM account_drive_settings").all()).results;
  protectedOutput({raw:JSON.stringify(vault)});
  assert.equal(vault.length,2);
  const [one,two]=vault;
  const replaceEnvelope=async value=>db.prepare("UPDATE account_drive_settings SET ciphertext=? WHERE user_id=?").bind(value,one.user_id).run();
  await replaceEnvelope(two.ciphertext);
  const tamper=await mf.dispatchFetch(new URL("/api/v2/"+driveDevice,root),{headers:{Authorization:"Bearer "+phone}});
  const tamper2=await mf.dispatchFetch(new URL("/api/v2/"+driveDevice,root),{headers:{Authorization:"Bearer "+pad}});
  assert.deepEqual([tamper.status,tamper2.status].sort(),[200,503]);
  protectedOutput({raw:await (tamper.status===503?tamper:tamper2).text()});
  await replaceEnvelope(one.ciphertext);
  protectedOutput(await api(drives,member,{revision:1,drives:{quark:"__puus="+second,uc:null}},"PATCH"));
  const changed=await api(driveDevice,phone,undefined,"GET",200,conditional);
  assert.equal(changed.data.drives.quark,"__puus="+second);
  assert.equal("uc" in changed.data.drives,false);
  assert.equal(changed.data.drives.ali,seed);
  protectedOutput(await api(drives,member,{revision:2,drives:Object.fromEntries(Object.keys(credentials).map(k=>[k,null]))},"PATCH"));
  assert.deepEqual((await api(driveDevice,tv)).data,{schemaVersion:1,revision:3,drives:{}});
  for(const token of apple){
    const refreshed=await api(driveDevice,token);
    assert.deepEqual(refreshed.data.drives,{});
    const {deviceId}=(await api("me",token)).data;
    await api("me/devices/"+deviceId,member,{},"DELETE");
    await api(device,token,undefined,"GET",401);
    await api(driveDevice,token,undefined,"GET",401,{"If-None-Match":refreshed.headers.get("etag")});
    await api("me/series-schedule",token,undefined,"GET",401);
    await api("me/series-schedule",token,{items:[]},"PATCH",401,{"If-Match":'"0"'});
  }
  assert.deepEqual((await api(driveDevice,win)).data,{schemaVersion:1,revision:3,drives:{}});
  await api("me/devices/"+desktop.deviceId,member,{},"DELETE");
  for(const path of [driveDevice,device,schedule])await api(path,win,undefined,"GET",401);
  await api(schedule,win,{items:[]},"PATCH",401,match(2));
  console.log("PASS Windows metadata, drive updates and device revocation");
  console.log("PASS drive credentials, owner isolation, envelope validation, change and removal");
  await checkQr({api,web,viewer,member,db,pad});
  const current=(await api("me",pad)).data;
  await api("me/devices/"+current.deviceId,viewer,{},"DELETE");
  await api(device,pad,undefined,"GET",401);
  await api(driveDevice,pad,undefined,"GET",401,{"If-None-Match":otherAccount.headers.get("etag")});
  console.log("PASS masked Web reads, device scope, reset, wrong account, encrypted storage and revocation");
  if(process.argv.includes("--browser")) {
    // The role checks and this browser share the fixture's 20 logins/minute.
    // Leave room for both form submissions without changing the service or its counters.
    const minute=Math.floor(Date.now()/60000);
    const used=loginMinutes.filter(t=>t===minute).length;
    if(used+2>20){
      console.log("Waiting for the next browser login window after",used,"fixture logins");
      const end=(minute+1)*60000;
      while(Date.now()<end) await new Promise(resolve=>setTimeout(resolve,end-Date.now()));
    }
    const { chromium }=await import("playwright-core");
    const browser=await chromium.launch({channel:"msedge",headless:true});
    try {
      const page=await browser.newPage({viewport:{width:1366,height:900}});
      page.setDefaultTimeout(7000);
      const errors=[];
      page.on("pageerror",e=>errors.push(e.name));
      async function signIn(username){
        await page.getByLabel("用户名",{exact:true}).fill(username);
        await page.locator('[autocomplete="current-password"]').fill(pw);
        const [reply]=await Promise.all([
          page.waitForResponse(r=>r.request().method()==="POST"&&new URL(r.url()).pathname==="/api/v2/auth/login"),
          page.locator('[data-action="login"]').click()
        ]);
        assert.equal(reply.status(),200,"browser sign-in");
      }
      const nav=key=>page.locator('[data-page="'+key+'"]').click();
      const click=(name,target=page)=>target.getByRole("button",{name,exact:true}).click();
      const dialog=page.getByRole("dialog");
      const save=async()=>{
        await click("保存",dialog);
        await dialog.waitFor({state:"hidden"});
      };
      const rejectOverflow=async(limit,prefix="")=>{
        const field=dialog.locator('input[type=password]');
        await field.fill(prefix.padEnd(limit,"a"));
        assert.equal(await field.evaluate(el=>el.validity.valid),true);
        // Exercise keyboard entry separately from the paste handler. Native maxlength would
        // silently drop this last character and permit saving the truncated credential.
        await field.press("End");
        await field.press("b");
        assert.equal((await field.inputValue()).length,limit+1);
        assert.equal(await field.evaluate(el=>el.validity.valid),false);
        await click("保存",dialog);
        await dialog.getByRole("alert").filter({hasText:String(limit)}).waitFor();
        await field.press("Backspace");
        assert.equal(await field.evaluate(el=>el.validity.valid),true);
        assert.equal(await dialog.getByRole("alert").count(),0);
      };
      await page.goto(root.href);
      await signIn("owner");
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
      assert.equal(await page.locator('[data-page="drives"]').count(),0);
      assert.equal(await page.locator('[data-page="devices"]').count(),0);
      assert.equal(await page.locator('.sidebar button.sidebar-foot').count(),0,
        "no client sync shortcut on the administrator dashboard");
      await nav("metadata");
      await click("配置 TMDB");
      assert.equal(await dialog.getByLabel("使用方式").count(),0);
      await dialog.getByLabel("TMDB API Key 或 v4 Token").fill(readToken);
      await dialog.getByLabel("资料语言").selectOption("zh-TW");
      const proxy=dialog.getByLabel("接口代理（可选）");
      await proxy.fill("https://bad_host.example.invalid");
      await click("保存",dialog);
      await dialog.getByRole("alert").filter({hasText:"HTTPS 代理"}).waitFor();
      await mediaHttp(tv,"2",tvCleared.tag,304);
      await proxy.fill("https://PROXY.example.invalid:443/api/3/");
      await dialog.getByLabel("图片代理（可选）").fill("https://images.example.invalid:8443/img/t/p/");
      await save();
      const active=(await api(device,tv)).data;
      assert.equal(active.tmdb.language,"zh-TW");
      assert.equal(active.tmdb.apiProxy,"https://proxy.example.invalid/api/3");
      assert.equal(active.tmdb.imageProxy,"https://images.example.invalid:8443/img/t/p");
      assert.ok(active.tmdb.apiKey===readToken);
      const tmdbOnly=await mediaHttp(tv,"2",tvCleared.tag);
      sameProfile(tmdbOnly.data.mdblist,{mode:"disabled"});
      await page.setViewportSize({width:390,height:844});
      await click("配置 TMDB");
      assert.equal(await dialog.locator('input[type=password]').inputValue(),"");
      await rejectOverflow(2048);
      await click("取消",dialog);
      assert.ok((await api(device,tv)).data.tmdb.apiKey===readToken);
      await click("配置 MDBList");
      assert.equal(await dialog.getByLabel("使用方式").count(),0);
      await dialog.getByLabel("MDBList API Key").fill(otherSecret);
      await save();
      const both=await mediaHttp(tv,"2",tmdbOnly.tag);
      sameProfile(both.data.tmdb,active.tmdb);
      assert.ok(both.data.mdblist.apiKey===otherSecret);
      assert.equal(both.data.ratings.rotten,false);
      await click("配置详情页评分");
      assert.equal(await dialog.getByLabel("使用网站配置").count(),0);
      await dialog.getByLabel("豆瓣").uncheck();
      await dialog.getByLabel("烂番茄").check();
      await save();
      const updated=(await api(device,phone)).data;
      sameProfile(updated,{...both.data,revision:both.data.revision+1,ratings:{...ratingFlags,douban:false,rotten:true}});
      const tvUpdated=await mediaHttp(tv,"2",both.tag);
      sameProfile(tvUpdated.data,updated);
      assertPrivate(await api(media,admin));
      assertPrivate({raw:await page.content()});
      await click("清除 MDBList 密钥");
      await click("确认清除",dialog);
      await dialog.waitFor({state:"hidden"});
      const removed=await mediaHttp(tv,"2",tvUpdated.tag);
      sameProfile(removed.data.mdblist,{mode:"disabled"});
      sameProfile(removed.data.tmdb,active.tmdb);
      sameProfile((await api(device,phone)).data,removed.data);
      await page.setViewportSize({width:1366,height:900});
      await click("账户菜单");
      await click("退出登录");
      await signIn("primary");
      await nav("drives");
      assert.equal(await page.locator('[data-page="metadata"]').count(),0);
      assert.equal(await page.locator('[data-page="recycle-bin"]').count(),0);
      assert.equal(await page.locator('[data-page="devices"]').count(),1);
      assert.equal(await page.locator('.sidebar').getByRole("button",{name:"客户端同步",exact:true}).count(),1);
      await page.setViewportSize({width:390,height:844});
      await click("配置 夸克网盘");
      await dialog.getByLabel("网盘凭证").fill(credentials.quark);
      await save();
      assert.equal((await api(driveDevice,phone)).data.drives.quark,credentials.quark);
      await click("替换 夸克网盘");
      assert.equal(await dialog.getByLabel("网盘凭证").inputValue(),"");
      await rejectOverflow(8192,"__pus=");
      assert.ok((await api(driveDevice,phone)).data.drives.quark===credentials.quark);
      await dialog.getByLabel("网盘凭证").fill("__pus="+second);
      await save();
      assert.equal((await api(driveDevice,tv)).data.drives.quark,"__pus="+second);
      protectedOutput({raw:await page.content()});
      protectedOutput({raw:await page.evaluate(()=>JSON.stringify([localStorage,sessionStorage]))});
      await click("清除 夸克网盘");
      await click("确认清除",dialog);
      await dialog.waitFor({state:"hidden"});
      assert.deepEqual((await api(driveDevice,phone)).data.drives,{});
      // A second session saves first. Hold the conflict reload, then fail it once. The stale
      // editor and previous success notice must stay gone, and retry must use the new revision.
      await click("配置 夸克网盘");
      const draftInput=await dialog.getByLabel("网盘凭证").elementHandle();
      await draftInput.fill("__pus="+second);
      const revision=(await api(drives,member)).data.revision;
      await api(drives,member,{revision,drives:{quark:credentials.quark}},"PATCH");
      const endpoint=new URL("/api/v2/"+drives,root).href;
      let release;
      const gate=new Promise(resolve=>{release=resolve});
      await page.route(endpoint,async route=>{
        if(route.request().method()!=="GET")return route.continue();
        await gate;
        return route.fulfill({status:503,json:{error:"drive_unavailable",requestId:"fixture"}});
      });
      try{
        const reload=page.waitForRequest(r=>r.method()==="GET"&&r.url()===endpoint);
        await save();
        await reload;
        assert.equal(await draftInput.evaluate(el=>el.value.length),0);
        assert.equal(await page.locator("[data-drive],.alert.notice").count(),0);
        await page.getByText("正在读取…",{exact:true}).waitFor();
      }finally{release()}
      await page.getByRole("alert").filter({hasText:"无法读取最新设置"}).waitFor();
      assert.equal(await page.locator("[data-drive],.alert.notice").count(),0);
      await page.unroute(endpoint);
      await click("重新加载");
      await click("替换 夸克网盘");
      assert.equal(await dialog.getByLabel("网盘凭证").inputValue(),"");
      assert.ok((await api(driveDevice,phone)).data.drives.quark===credentials.quark);
      await dialog.getByLabel("网盘凭证").fill("__pus="+second);
      await save();
      assert.ok((await api(driveDevice,phone)).data.drives.quark==="__pus="+second);
      console.log("PASS private settings input limits, failed conflict refresh and explicit retry");
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1),false);
      assertPrivate({raw:await page.content()});
      assertPrivate({raw:await page.evaluate(()=>JSON.stringify([localStorage,sessionStorage]))});
      await checkQrBrowser({page,dialog,click,api,phone});
      assert.deepEqual(errors,[]);
      console.log("PASS browser live add, edit, preview, metadata, ratings and private fields");
    } finally {await browser.close()}
  }
  await checkUcTv({api,member,phone,tv});
  console.log("PASS managed media, "+checks+" HTTP checks");
}finally{await mf.dispose()}
