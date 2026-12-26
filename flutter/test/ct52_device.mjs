// Isolated, short-lived Web accounts. No access to a developer server or
// external provider. Request and reply data travel only over the child pipes.
import { createRequire } from "node:module";
const web = createRequire(new URL("../../web/package.json",import.meta.url));
const { Miniflare } = web("miniflare");
const { build } = web("esbuild");
import { randomBytes } from "node:crypto";
import { readdir, readFile } from "node:fs/promises";
import { createInterface } from "node:readline";

const script = (await build({
  entryPoints:["worker/src/index.ts"], bundle:true, write:false, format:"esm",
  platform:"browser", external:["cloudflare:workers"]
})).outputFiles[0].text;
const random = () => randomBytes(32).toString("base64");
const bootstrap = random(), password = random();
const mf = new Miniflare({
  script, modules:true, compatibilityDate:"2025-11-01", d1Databases:["DB"],
  durableObjects:{PUBLISHER:{className:"PublishCoordinator",useSQLite:true}},
  queueProducers:{JOBS:"desktop-fixture"},queueConsumers:{"desktop-fixture":{maxBatchSize:1,maxBatchTimeout:0}},
  bindings:{STAGE:"local",BOOTSTRAP_SECRET:bootstrap,CATALOG_KEY:random(),
    DRIVE_KEY:random(),METADATA_KEY:random(),LIBRARY_SYNC_ENABLED:"1",LIBRARY_PAGE_SECRET:random()},
  outboundService:async () => new Response(null,{status:403}),
  serviceBindings:{ASSETS:async () => new Response("")}
});
try {
  const root = await mf.ready;
  const db = await mf.getD1Database("DB");
  for (const name of (await readdir("migrations")).filter(n=>n.endsWith(".sql")).sort()) {
    const sql = await readFile("migrations/"+name,"utf8");
    await db.exec(sql.split(/\r?\n/).filter(x=>x.trim() && !x.trim().startsWith("--")).join("\n"));
  }
  const fetchLocal = (path,method,data,headers) => mf.dispatchFetch(new URL(path,root),{
    method, headers:{...headers,...(data==null?{}:{"Content-Type":"application/json"})},
    body:data==null?undefined:JSON.stringify(data)
  });
  async function api(path,headers,data,method="POST") {
    const result = await fetchLocal("/api/v2/"+path,method,data,headers);
    if (!result.ok) throw Error("fixture failed at "+path+" "+result.status);
    return result;
  }
  const auth = token => ({Authorization:"Bearer "+token});
  async function browser(username) {
    const r = await api("auth/login",{Origin:root.origin},{username,password});
    return {Origin:root.origin,Cookie:r.headers.getSetCookie().map(c=>c.split(";")[0]).join("; "),"X-CSRF-Token":(await r.json()).csrf};
  }
  await api("bootstrap",auth(bootstrap),{username:"owner",password});
  const admin = await browser("owner");
  await api("admin/users",admin,{username:"desktop",role:"vip",password});
  const user = await browser("desktop");
  const phone = await (await api("auth/login",{},{
    username:"desktop",password,clientKind:"android_phone",installationId:"ct52-phone"
  })).json();
  await api("admin/custom-lines",admin,{site:{type:1,name:"示例点播",api:"https://media.invalid/api"}});
  await api("admin/custom-lines",admin,{live:{name:"示例直播",url:"https://media.invalid/list.m3u"}});
  await api("me/subscription/generate",auth(phone.accessToken),{});
  await api("me/media-settings",admin,{revision:0,tmdb:{mode:"enabled",apiKey:randomBytes(16).toString("hex"),language:"zh-TW"}},"PATCH");
  await api("me/drive-settings",user,{revision:0,drives:{uc:"__pus="+randomBytes(24).toString("hex")}},"PATCH");
  const reply = obj => process.stdout.write(JSON.stringify(obj)+"\n");
  reply({password,phoneId:phone.deviceId});
  for await (const line of createInterface({input:process.stdin})) {
    const {control,path,method,data,token,etag,ifMatch,schema} = JSON.parse(line);
    if (control==="reset") {
      await api("me/media-settings",admin,{revision:1,tmdb:{mode:"disabled",apiKey:null}},"PATCH");
      await api("me/drive-settings",user,{revision:1,drives:{uc:null}},"PATCH");
      const library = await (await api("me/library/snapshot?limit=100",auth(phone.accessToken),null,"GET")).json();
      const schedule = await (await api("me/series-schedule",auth(phone.accessToken),null,"GET")).json();
      reply({library,items:schedule.items});
      continue;
    }
    if (!path.startsWith("/api/v2/")) throw Error("unexpected path");
    const r = await fetchLocal(path,method,data,{
      ...(token?auth(token):{}),...(etag?{"If-None-Match":etag}:{}),
      ...(ifMatch?{"If-Match":ifMatch}:{}),...(schema?{"X-Library-Schema":String(schema)}:{})
    });
    reply({status:r.status,body:await r.text(),etag:r.headers.get("etag")});
  }
} finally {
  await mf.dispose();
}
