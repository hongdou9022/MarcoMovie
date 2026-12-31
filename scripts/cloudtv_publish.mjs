// Only the opt-in publication job has a token. The signing key is unavailable
// in that step. No network request is made when importing this module.
import { createHash, createPublicKey } from "node:crypto";
import { openAsBlob, readFileSync, createReadStream, statSync, readdirSync } from "node:fs";
import { isDeepStrictEqual } from "node:util";
import { basename, join } from "node:path";
import { pathToFileURL } from "node:url";
import { releaseTag, verifyIndex } from "../web/shared/update-policy.mjs";
import { checkLegacy } from "./cloudtv_sign.mjs";

function ensure(value, message) {
  if (!value) throw Error(message);
}

async function fingerprint(path) {
  const digest=createHash("sha256");
  for await (const chunk of createReadStream(path)) digest.update(chunk);
  return { path, name:basename(path), size:statSync(path).size, digest:"sha256:"+digest.digest("hex") };
}

export async function verifiedAssets(dir,repository,spki,now=Date.now()) {
  const entry=JSON.parse(readFileSync(join(dir,"entry.json"),"utf8"));
  const aggregate=await verifyIndex(readFileSync(join(dir,"index.json"),"utf8"),repository,now,spki);
  ensure(aggregate.doc.releases.some(r=>isDeepStrictEqual(r,entry)), "Missing release from signed index");
  if(entry.platform.startsWith("android-") && repository==="hongdou9022/MarcoMovie") {
    checkLegacy(entry,JSON.parse(readFileSync(join(dir,"legacy.json"),"utf8")));
  }
  const folder=join(dir,"assets");
  const snapshot="cloudtv-"+entry.channel+".json";
  const signed=await verifyIndex(readFileSync(join(folder,snapshot),"utf8"),repository,now,spki);
  ensure(isDeepStrictEqual(signed.doc.releases,[entry]),"Mismatched snapshot");
  const files=[await fingerprint(join(folder,snapshot))];
  for(const asset of Object.values(entry.artifacts)){
    const apple=entry.platform==="ios";
    const name=apple?"MarcoMovie-"+entry.versionName+"-ios15-unsigned.ipa":basename(asset.url);
    const stamp=await fingerprint(join(folder,name));
    if(!apple)ensure(stamp.size===asset.size && stamp.digest==="sha256:"+asset.sha256,"Staged file changed");
    const sidecar=join(folder,name+".sha256");
    ensure(readFileSync(sidecar,"ascii")===stamp.digest.slice(7)+"  "+name+"\n","Incorrect digest sidecar");
    files.push(stamp,await fingerprint(sidecar));
  }
  ensure(readdirSync(folder).length===files.length,"Unexpected assets in staging directory");
  return {entry,files};
}

function checkAssets(remote,files,complete) {
  const seen=new Set();
  for(const asset of remote){
    const expected=files.find(file=>file.name===asset.name);
    ensure(expected && !seen.has(asset.name) && asset.state==="uploaded" &&
      asset.digest===expected.digest && asset.size===expected.size,"Unverified or unexpected GitHub release asset");
    seen.add(asset.name);
  }
  const missing=files.filter(file=>!seen.has(file.name));
  ensure(!complete || missing.length===0,"Incomplete GitHub release");
  return missing;
}

// All routes are anchored to this repository. Never forward auth to a
// redirect, even if the release response contains another upload_url.
export async function publish({entry,files,repo,sha,request}) {
  const tag=releaseTag(entry), preview=entry.channel==="preview";
  const route="releases/tags/"+encodeURIComponent(tag);
  let item=await request("GET",route,null,true);
  if(!item) {
    // Drafts may not be visible through the tag route.
    const list=await request("GET","releases?per_page=100");
    item=list.find(x=>x.tag_name===tag);
  }
  if(!item){
    // Refuse to silently reuse an unrelated pre-existing tag.
    ensure(!await request("GET","git/ref/tags/"+tag,null,true),"Existing tag without a release");
    item=await request("POST","releases",{
      tag_name:tag,target_commitish:sha,draft:true,prerelease:preview,make_latest:"false",
      name:"CloudTV "+entry.platform+" "+entry.versionName,
      body:entry.notes+(entry.platform==="ios"?"\n\niOS / iPadOS 未签名安装包，需按分发渠道签名。":""),
    });
  }
  ensure(Number.isSafeInteger(item.id) && item.id>0 && item.tag_name===tag && item.prerelease===preview,
    "Release identity or channel mismatch");
  const endpoint="releases/"+item.id;
  const assets=()=>request("GET",endpoint+"/assets?per_page=100");
  if(item.draft){
    ensure(item.target_commitish===sha,"Draft belongs to another commit");
    const pending=checkAssets(await assets(),files,false);
    for(const file of pending){
      const response=await request("UPLOAD",endpoint+"/assets?name="+encodeURIComponent(file.name),file);
      checkAssets([response],[file],true);
    }
    checkAssets(await assets(),files,true);
    await request("PATCH",endpoint,{draft:false,prerelease:preview,make_latest:"false"});
  }
  const visible=await request("GET",route);
  ensure(visible.id===item.id && visible.tag_name===tag && visible.draft===false && visible.prerelease===preview,
    "Release is not public");
  checkAssets(await assets(),files,true);
  const ref=await request("GET","git/ref/tags/"+tag);
  ensure(ref.object.type==="commit" && ref.object.sha===sha,"Release tag does not point to the verified commit");
  return {repository:repo,tag};
}

function github(repo,token) {
  return async (method,route,data,optional=false)=>{
    const upload=method==="UPLOAD";
    const host=upload?"uploads.github.com":"api.github.com";
    const headers={Accept:"application/vnd.github+json","User-Agent":"CloudTV-Release/1",Authorization:"Bearer "+token};
    let body;
    if(upload){
      body=await openAsBlob(data.path);
      headers["Content-Type"]="application/octet-stream";
      headers["Content-Length"]=String(data.size);
    } else if(data) {
      body=JSON.stringify(data);
      headers["Content-Type"]="application/json";
    }
    const response=await fetch("https://"+host+"/repos/"+repo+"/"+route,{
      body,headers,method:upload?"POST":method,redirect:"error",signal:AbortSignal.timeout(upload?900000:30000),
    });
    if(response.status===404 && optional)return null;
    ensure(response.ok,"GitHub release request failed, HTTP "+response.status);
    return response.json();
  };
}

async function main(dir){
  const env=process.env,repo=env.GITHUB_REPOSITORY,sha=env.GITHUB_SHA;
  ensure(env.GITHUB_ACTIONS==="true" && env.GITHUB_EVENT_NAME==="workflow_dispatch" &&
    env.GITHUB_REF==="refs/heads/cloudtv" && /^[0-9a-f]{40}$/.test(sha) && env.GH_TOKEN,
    "Use the CloudTV release workflow on the cloudtv branch");
  const key=createPublicKey(readFileSync(new URL("./cloudtv-update-public.pem",import.meta.url)));
  const spki=key.export({type:"spki",format:"der"}).toString("base64");
  const {entry,files}=await verifiedAssets(dir,repo,spki);
  ensure(entry.platform===env.CLOUDTV_TARGET && entry.channel===env.CLOUDTV_CHANNEL,"Wrong release");
  await publish({entry,files,repo,sha,request:github(repo,env.GH_TOKEN)});
}
if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href)await main(process.argv[2]);
