import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createHash, createPublicKey } from "node:crypto";
import { signingFixture, payload, release, repository } from "../web/tests/update-fixture.mjs";
import { verifyIndex, releaseTag, advanceHistory, validateIndex } from "../web/shared/update-policy.mjs";
import { sealIndex, checkLegacy } from "./cloudtv_sign.mjs";
import { publish, verifiedAssets } from "./cloudtv_publish.mjs";

const {privateKey, spki, envelope} = signingFixture();
const publicKey = createPublicKey(privateKey);
const now = Date.now(), issuedAt=now-3600000;
const args={repository,publicKey,privateKey,now,issuedAt};
const seal=(entry,previous,more)=>sealIndex({...args,entry,previous,...more});
const inspect=async raw=>(await verifyIndex(raw,repository,now,spki)).doc;
const sample = release("android-tv",141);
const day=86400000;

test("all four platforms and both channels, stable and preview can share identical bytes",async()=>{
  let previous;
  for(const platform of ["android-mobile","android-tv","windows","ios"]) {
    for(const channel of ["preview","stable"]){
      const item=release(platform,140,channel);
      const {index,asset}=await seal(item,previous);
      assert.deepEqual((await inspect(asset)).releases,[item]);
      assert.equal((await inspect(index)).serial,previous?(await inspect(previous)).serial+1:issuedAt);
      previous=index;
    }
  }
  assert.equal((await inspect(previous)).releases.length,8);
  const {index}=await seal(sample,previous);
  const next=await inspect(index);
  assert.equal(next.releases.length,8);
  assert(next.releases.some(r=>r.platform==="android-tv"&&r.channel==="preview"&&r.build===140));
  await assert.rejects(seal(release("android-tv",139),index));
  await assert.rejects(seal({...sample,notes:"rewritten"},index));
  const swapped=structuredClone(sample);
  swapped.artifacts["arm64-v8a"].size++;
  await assert.rejects(seal(swapped,index));
  await assert.rejects(seal({...swapped,channel:"preview"},index));
  await assert.rejects(seal(sample,index,{repository:"Other/Repo"}));
  await assert.rejects(seal(sample,index,{issuedAt:issuedAt-1}));
  await assert.rejects(seal(sample,index,{issuedAt:now-9*day}));
});

test("expired predecessor constrains promotion and modified signatures do not verify",async()=>{
  const old={...payload(51,[sample]),issuedAt:now-30*day,expiresAt:now-3*day};
  const raw=JSON.stringify(envelope(old));
  await assert.rejects(inspect(raw));
  await assert.rejects(seal(release("android-tv",20),raw));
  const next=await seal(release("android-tv",142),raw);
  assert.equal((await inspect(next.index)).releases[0].build,142);
  const forged=JSON.parse(raw);
  forged.payload=envelope(payload(51,[])).payload;
  await assert.rejects(seal(sample,JSON.stringify(forged)));
  await assert.rejects(inspect(JSON.stringify({...JSON.parse(next.index),schema:2})));
  await assert.rejects(inspect(next.index+" ".repeat(65536)));
  await assert.rejects(seal(sample,undefined,{publicKey:createPublicKey(signingFixture().privateKey)}));
  const short=JSON.parse(next.asset);
  short.signature=short.signature.slice(0,-4);
  await assert.rejects(inspect(JSON.stringify(short)));
});

test("publisher rejects bad identities, destinations, OS, size, version and platform",async()=>{
  const invalid=[
    {platform:"appletv"},{channel:"all"},{versionName:"1.2.3-rc"},{versionName:"2.3.4-rc..2"},
    {build:1.1},{build:2147483647},{minOS:0},{minOS:1000},{notes:"🎬".repeat(1001)},
    {artifacts:{}},{artifacts:{arm64:{url:"https://github.com/"}}},
  ];
  for (const change of invalid)await assert.rejects(seal({...sample,...change}));
  for (const change of [{url:"https://github.com/"},{sha256:"A".repeat(64)},{size:0},{size:134217729},{extra:true}]) {
    const item=structuredClone(sample);
    Object.assign(item.artifacts["arm64-v8a"],change);
    await assert.rejects(seal(item));
  }
  const previous=advanceHistory({},[sample]);
  assert.throws(()=>advanceHistory(previous,[release("android-tv",140)]));
  assert.throws(()=>validateIndex(payload(1,[sample,sample]),repository,now));
  const apple=release("ios",123);
  apple.artifacts.arm64.url="https://testflight.apple.com/join/T123";
  await seal(apple);
  apple.artifacts.arm64.url+="/../another";
  await assert.rejects(seal(apple));
  const {build,platform,channel,versionName,minOS,notes,artifacts}=sample;
  const legacy={schema:2,platform,channel,versionName,versionCode:build,minSdk:minOS,notes,artifacts};
  checkLegacy(sample,legacy);
  assert.throws(()=>checkLegacy(sample,{...legacy,minSdk:24}));
});

async function stage(t) {
  const dir=mkdtempSync(join(tmpdir(),"ct-publish-"));
  t.after(()=>rmSync(dir,{force:true,recursive:true}));
  const assets=join(dir,"assets");
  mkdirSync(assets);
  const entry=release("windows",80);
  const body=Buffer.from("public build fixture");
  const file=entry.artifacts.x64;
  const name=file.url.split("/").at(-1);
  file.size=body.length;
  file.sha256=createHash("sha256").update(body).digest("hex");
  writeFileSync(join(assets,name),body);
  writeFileSync(join(assets,name+".sha256"),file.sha256+"  "+name+"\n");
  const sealed=await seal(entry);
  writeFileSync(join(assets,"cloudtv-stable.json"),sealed.asset);
  writeFileSync(join(dir,"index.json"),sealed.index);
  writeFileSync(join(dir,"entry.json"),JSON.stringify(entry));
  return {dir,name,entry,files:(await verifiedAssets(dir,repository,spki,now)).files};
}

test("verify staged bytes again immediately before uploading", async t=>{
  const {dir,name,files}=await stage(t);
  assert.equal(files.length,3);
  writeFileSync(join(dir,"assets",name),"replacement");
  await assert.rejects(verifiedAssets(dir,repository,spki,now),/changed/);
});

function mockGithub() {
  const uploads=[],calls=[];
  let remote=null;
  const request=async(method,route,body,optional)=>{
    calls.push(method+" "+route);
    if(method==="POST")return remote={id:17,...body};
    if(method==="PATCH")return Object.assign(remote,body);
    if(method==="UPLOAD"){
      const {name,size,digest}=body;
      uploads.push({name,size,digest,state:"uploaded"});
      return uploads.at(-1);
    }
    if(route.startsWith("git/ref/"))return remote?{object:{type:"commit",sha:remote.target_commitish}}:null;
    if(route.startsWith("releases/tags/")){
      if(!remote)assert(optional);
      return remote;
    }
    if(route==="releases?per_page=100")return [];
    if(route==="releases/17/assets?per_page=100")return uploads;
    throw Error("Unexpected API path");
  };
  return {request,calls,uploads};
}

test("draft, upload, verify, publish, confirm visible assets and ref, retry without overwrite",async t=>{
  const {entry,files}=await stage(t);
  const gh=mockGithub(),req={entry,files,repo:repository,sha:"a".repeat(40),request:gh.request};
  const done=await publish(req);
  assert.equal(done.tag,releaseTag(entry));
  assert.equal(gh.uploads.length,3);
  assert(gh.calls.lastIndexOf("GET releases/17/assets?per_page=100")>gh.calls.indexOf("PATCH releases/17"));
  assert.equal(gh.calls.at(-1),"GET git/ref/tags/"+releaseTag(entry));
  await publish(req);
  assert.equal(gh.uploads.length,3);
  await assert.rejects(publish({...req,sha:"b".repeat(40)}),/tag/);
  gh.uploads[0].digest="sha256:"+"0".repeat(64);
  await assert.rejects(publish(req),/asset/);
});

test("failed or corrupt upload never publishes a draft",async t=>{
  const {entry,files}=await stage(t);
  for(const failure of ["corrupt","interrupted","missing"]){
    const gh=mockGithub();
    const request=async(...args)=>{
      const data=await gh.request(...args);
      if(args[0]==="UPLOAD"){
        if(failure==="corrupt")data.size++;
        if(failure==="interrupted")throw Error("network");
        if(failure==="missing")gh.uploads.pop();
      }
      return data;
    };
    await assert.rejects(publish({entry,files,repo:repository,sha:"a".repeat(40),request}));
    assert(!gh.calls.includes("PATCH releases/17"));
  }
});
