import assert from "node:assert/strict";
import { randomBytes, createHash, randomUUID } from "node:crypto";
import { Miniflare } from "miniflare";
import { build } from "esbuild";
import { readFile, readdir } from "node:fs/promises";
import { resolve, relative } from "node:path";
import { signingFixture, payload, release, repository } from "./update-fixture.mjs";
import { authHeaders, webLogin } from "./web-auth.mjs";

const { spki, envelope } = signingFixture();
const bundle = (await build({
  stdin: {
    contents: `import app, { PublishCoordinator } from "./worker/src/index.ts";
      import { checkUpdates } from "./worker/src/updates.ts";
      export { PublishCoordinator };
      export default { async fetch(r, env, ctx) {
        if (new URL(r.url).pathname === "/_fixture_updates") {
          await checkUpdates(env);
          return Response.json({});
        }
        return app.fetch(r, env, ctx);
      }};`,
    resolveDir: process.cwd(), loader: "ts",
  },
  plugins: [{ name: "ephemeral-pin", setup(b) {
    b.onLoad({filter:/[\\/]update-key\.ts$/}, () => ({ contents: "export const UPDATE_SPKI = " + JSON.stringify(spki) }));
  }}],
  write: false, bundle: true, format: "esm", platform: "browser", external: ["cloudflare:workers"],
})).outputFiles[0].text;
const bootstrap = randomBytes(32).toString("hex");
const password = randomBytes(16).toString("hex");
const assets = resolve("dist/admin");
const requests = [];
let serve = () => new Response(null, {status:404});
const mf = new Miniflare({
  modules:true, script:bundle, compatibilityDate:"2025-11-01", d1Databases:["DB"],
  bindings:{STAGE:"local",BOOTSTRAP_SECRET:bootstrap,TEST_UPDATE_PUBLIC:spki},
  outboundService: async req => {
    requests.push(req);
    return serve(req);
  },
  serviceBindings:{ASSETS:async req=>{
    const file=resolve(assets,"."+new URL(req.url).pathname);
    if(relative(assets,file).startsWith(".."))return new Response(null,{status:404});
    try{return new Response(await readFile(file),{headers:{"Content-Type":file.endsWith(".js")?"text/javascript":file.endsWith(".css")?"text/css":"text/html"}})}
    catch{return new Response(null,{status:404})}
  }},
});
const root = await mf.ready, db = await mf.getD1Database("DB");
const path = "admin/updates";
let checks = 0;
async function call(route, auth, body, expect=200, headers={}) {
  const result = await mf.dispatchFetch(new URL("/api/v2/" + route, root), {
    method: !body ? "GET" : route===path ? "PATCH" : "POST",
    body: body && JSON.stringify(body),
    headers: { ...authHeaders(auth), ...(body ? {"Content-Type":"application/json"} : {}), ...headers },
  });
  const data = await result.json();
  assert.equal(result.status,expect,route+" "+result.status+" "+(data.error??""));
  assert.match(result.headers.get("Cache-Control") ?? "",/no-store/);
  checks++;
  return data;
}
async function device(user, kind) {
  const token=randomBytes(32).toString("hex"), id=randomUUID();
  const hash=createHash("sha256").update(token).digest("hex");
  await db.prepare("INSERT INTO devices(id,user_id,installation,kind,last_seen) VALUES(?,?,?,?,0)")
    .bind(id,user,randomUUID(),kind).run();
  await db.prepare("INSERT INTO sessions VALUES(?,?,?,?,?,?,?,?,?,?,0)")
    .bind(randomUUID(),user,id,randomUUID(),1,hash,randomUUID(),randomUUID(),Date.now()+86400000,Date.now()+86400000).run();
  return token;
}
const tick = async () => {
  const response = await mf.dispatchFetch(new URL("/_fixture_updates",root));
  assert.equal(response.status,200);
  await response.text();
};
const signed = (doc, etag='"good"') => () => Response.json(envelope(doc), {headers:{ETag:etag}});
try {
  for (const name of (await readdir("migrations")).filter(n=>n.endsWith(".sql")).sort()) {
    const src=await readFile("migrations/"+name,"utf8");
    await db.exec(src.split(/\r?\n/).filter(x=>x.trim()&&!x.trim().startsWith("--")).join("\n"));
  }
  await call("bootstrap",bootstrap,{username:"owner",password},201);
  const admin=await webLogin(mf,{username:"owner",password});
  await call("admin/users",admin,{username:"member",role:"vip",password},201);
  const member=await webLogin(mf,{username:"member",password});
  const uid=await db.prepare("SELECT id FROM users WHERE role='vip'").first("id");
  const tokens={};
  for (const kind of ["android_phone","android_pad","android_tv","windows","ios_phone","ios_pad"]) {
    tokens[kind]=await device(uid,kind);
  }
  const { android_tv:tv }=tokens;
  const url=(build=101,abi="armeabi-v7a",os=23,channel="stable") =>
    "me/updates?build="+build+"&abi="+abi+"&os="+os+"&channel="+channel;
  const get=()=>call(path,admin);
  let { settings, status }=await get();
  const save=async patch => {
    const out=await call(path,admin,{...settings,...patch});
    settings=out.settings;
    return out;
  };
  const check=(expect=200)=>call(path+"/check",admin,{revision:settings.revision},expect);
  const state=async (...q)=>(await call(url(...q),tv)).state;
  assert.equal(status.state,"never");
  assert.equal(settings.intervalHours,6);
  assert.equal(settings.repository,repository);
  assert.equal(settings.proxies.length,2);
  assert.equal(await state(),"disabled");
  await tick();
  assert.equal(requests.length,0);
  await call(path,null,null,401);
  await call(path,member,null,403);
  await call(path,tv,null,403);
  await call(path+"/check",member,{revision:0},403);
  await call(path,admin,settings,403,{"X-CSRF-Token":"wrong"});
  await call(path,admin,settings,409,{"X-CloudTV-Account":"other"});
  for (const auth of [admin,member]) await call(url(),auth,null,403);
  for (const q of ["me/updates",url()+"&build=4",url()+"&platform=windows",url("1.1"),url(0),url(1,"x64"),url(1,"arm64-v8a",0),url(1,"arm64-v8a",25,"beta")])
    await call(q,tv,null,400);
  const badProxy=["http://example.invalid","https://127.0.0.1","https://x.local","https://user@github.com",
    "https://github.com","https://github.com:443","https://github.com/a/../b","https://cdn.example.org/%2f",
    "https://cdn.example.org/?a=b","https://cdn.example.org/#frag","https://cdn.example.org//a","https://host","https://q.4"];
  for (const obj of [
    {provider:"html"},{unknown:1},{enabled:1},{allowPreview:0},{intervalHours:0},{intervalHours:25},
    {intervalHours:2.5},{intervalHours:"6"},{repository:"http://github.com/org/repo"},
    {repository:"https://github.com/org/repo/blob/main"},{repository:"../../etc"},{repository:"a--b/c"},
    {proxies:[...settings.proxies,...settings.proxies]},{proxies:null},
    ...badProxy.map(url=>({proxies:[{url,enabled:true}]})),
  ]) {
    const error=await call(path,admin,{...settings,...obj},400);
    assert.equal(error.error,"invalid_settings");
  }
  const initial=settings;
  const presets=settings.proxies.map(p=>p.url);
  assert.equal((await check()).status.state,"empty");
  assert.equal(await state(),"disabled");
  await save({repository:" https://github.com/"+repository+".git ",enabled:true,intervalHours:1});
  assert.equal(requests.length,1);
  await call(path,admin,initial,409);
  await call(path+"/check",admin,{revision:0},409);
  await tick();
  await tick();
  assert.equal(requests.length,2);
  assert.equal(await state(),"empty");
  const first=payload();
  serve=signed(first);
  const success=await check();
  assert.equal(success.status.state,"ready");
  assert.equal(success.releases.length,5);
  assert.equal(success.status.nextCheck-success.status.lastSuccess,3600000);
  assert.equal(requests.at(-1).url,"https://raw.githubusercontent.com/"+repository+"/cloudtv/updates/index.json");
  const n=requests.length;
  for (const [kind,token] of Object.entries(tokens)) {
    const abi=kind==="windows"?"x64":kind.startsWith("ios_")?"arm64":"arm64-v8a";
    const result=await call(url(9,abi,28),token);
    assert.deepEqual(result,{state:"available",repository,channel:"stable",proxies:presets,manifest:envelope(first)});
  }
  assert.equal(requests.length,n);
  assert.equal(await state(102),"current");
  assert.equal(await state(104),"current");
  assert.equal(await state(101,"armeabi-v7a",22),"incompatible");
  assert.equal((await call(url(102,"arm64-v8a",26,"preview"),tv)).state,"current");
  await save({allowPreview:true,intervalHours:24,proxies:[{url:"https://CDN.example.org/cache",enabled:true},{url:presets[1],enabled:false}]});
  const preview=await call(url(102,"arm64-v8a",26,"preview"),tv);
  assert.equal(preview.channel,"preview");
  assert.deepEqual(preview.proxies,["https://cdn.example.org/cache/"]);
  assert.equal(await state(102,"armeabi-v7a",24,"preview"),"incompatible");
  assert.equal((await call(url(101,"armeabi-v7a",24,"preview"),tv)).channel,"stable");
  serve=()=>new Response(null,{status:304});
  const hit=await check();
  assert.equal(hit.status.state,"ready");
  assert.equal(hit.status.nextCheck-hit.status.lastSuccess,86400000);
  assert.equal(requests.at(-1).headers.get("If-None-Match"),'"good"');
  for(const req of requests) {
    assert(!req.headers.has("Authorization")&&!req.headers.has("Cookie"));
    assert.equal(new URL(req.url).hostname,"raw.githubusercontent.com");
  }

  const forged=envelope(payload(2));
  forged.signature=(forged.signature[0]==="A"?"B":"A")+forged.signature.slice(1);
  const replaced=release("android-tv",102);
  replaced.artifacts["arm64-v8a"].sha256="0".repeat(64);
  const failures=[
    [()=>new Response(null,{status:404}),"unavailable"],
    [()=>new Response(null,{status:429,headers:{"Retry-After":"7200"}}),"rate_limited"],
    [()=>new Response(null,{status:302,headers:{Location:"https://github.com/"}}),"unavailable"],
    [()=>new Response("<html/>"),"invalid_manifest"],
    [()=>new Response("x".repeat(65537)),"invalid_manifest"],
    [()=>Response.json(forged),"invalid_manifest"],
    [signed({...payload(2),repository:"another/project"}),"invalid_manifest"],
    [signed({...payload(2),expiresAt:Date.now()-5000}),"invalid_manifest"],
    [signed(payload(1,[])),"invalid_manifest"],
    [signed(payload(2,[release("android-tv",98)])),"invalid_manifest"],
    [signed(payload(2,[replaced])),"invalid_manifest"],
  ];
  await save({intervalHours:1});
  for (const [res,expected] of failures) {
    serve=res;
    const count=requests.length;
    const x=await check();
    assert.equal(x.status.state,expected);
    assert.equal(x.status.cached,true);
    assert.equal(x.status.lastSuccess,hit.status.lastSuccess);
    if(expected==="rate_limited")assert(x.status.nextCheck-x.status.lastAttempt>=7200000);
    assert.deepEqual((await call(url(),tv)).manifest,envelope(first));
    assert.equal(requests.length,count+1);
  }
  serve=signed(payload(2,[]));
  assert.equal((await check()).status.state,"empty");
  assert.equal(await state(),"empty");
  serve=signed(payload(3,[replaced]));
  assert.equal((await check()).status.state,"invalid_manifest");
  assert.equal(await state(),"empty");
  serve=signed(first);
  assert.equal((await check()).status.state,"invalid_manifest");
  serve=signed(payload(3));
  assert.equal((await check()).status.state,"ready");
  const { promise:held,resolve:releaseRequest }=Promise.withResolvers();
  const { promise:started,resolve:arrive }=Promise.withResolvers();
  serve=async ()=>{arrive();await held;return signed(payload(4))()};
  const inFlight=check(409);
  try {
    await started;
    assert.equal((await get()).status.state,"checking");
    assert.equal((await check(409)).error,"check_running");
    assert.equal(await state(),"available");
    const switched=await save({repository:"https://github.com/Other/Repo/releases/",proxies:[]});
    assert.equal(switched.settings.repository,"Other/Repo");
    assert.equal(switched.status.lastSuccess,0);
    assert.equal(switched.status.state,"never");
    assert.deepEqual(switched.releases,[]);
  } finally { releaseRequest(); }
  await inFlight;
  assert.equal(await state(),"unavailable");
  serve=signed(first);
  assert.equal((await check()).status.state,"invalid_manifest");
  assert(!requests.at(-1).headers.has("If-None-Match"));
  const back=await save({repository,proxies:initial.proxies});
  assert.equal(back.status.state,"never");
  await tick();
  assert.equal(await state(),"available");
  const row=await db.prepare("SELECT manifest,serial FROM client_updates").first();
  assert.equal(row.serial,1);
  await db.prepare("UPDATE client_updates SET expires_at=1").run();
  assert.equal((await get()).status.state,"expired");
  assert.equal(await state(),"unavailable");
  await db.prepare("UPDATE client_updates SET expires_at=?").bind(first.expiresAt).run();
  await save({enabled:false,allowPreview:false});
  assert.equal(await state(),"disabled");
  if (process.argv.includes("--browser")) {
    const { checkBrowser }=await import("./browser-updates.mjs");
    await checkBrowser({root,password});
  }
  console.log("PASS client updates —",checks,"HTTP checks,",requests.length,"isolated upstream calls");
} finally {
  await mf.dispose();
}
