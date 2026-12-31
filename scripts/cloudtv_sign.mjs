// Run only in the signing step. There is no network access in this module.
import { createHash, createPrivateKey, createPublicKey, sign, timingSafeEqual } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { isDeepStrictEqual } from "node:util";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { advanceHistory, validateIndex, validateRelease, verifyIndex } from "../web/shared/update-policy.mjs";

function requireThat(value, why) {
  if (!value) throw Error(why);
}
const day = 86400000;
const publicDer = key => key.export({ type:"spki",format:"der" });
const serialize = obj => JSON.stringify(obj) + "\n";

export async function sealIndex({repository, entry, previous, privateKey, publicKey, issuedAt, now=Date.now()}) {
  requireThat(timingSafeEqual(publicDer(createPublicKey(privateKey)), publicDer(publicKey)), "Incorrect signing key");
  const spki = publicDer(publicKey).toString("base64");
  const issued = Number(issuedAt);
  requireThat(Number.isSafeInteger(issued) && issued > now - 7*day && issued <= now + 300000, "Stale build run");
  validateRelease(entry, repository);
  let releases = [], serial = issued;
  if(previous !== undefined) {
    // An expired but authentic predecessor still constrains the next build.
    // It is not used for client delivery. Re-signing requires an approved job.
    const hint = JSON.parse(Buffer.from(JSON.parse(previous).payload, "base64").toString()).issuedAt;
    requireThat(Number.isSafeInteger(hint) && hint <= issued, "Index is ahead of this run");
    const {doc} = await verifyIndex(previous, repository, hint, spki);
    const history = advanceHistory({}, doc.releases);
    advanceHistory(history,[entry]);
    const before = history[entry.platform+":"+entry.channel];
    if (before?.build === entry.build) {
      requireThat(isDeepStrictEqual(before, entry), "Existing release cannot change");
    }
    releases = doc.releases.filter(r=>r.platform!==entry.platform || r.channel!==entry.channel);
    serial = Math.max(serial,doc.serial+1);
  }
  releases.push(entry);
  releases.sort((a,b)=>(a.platform+":"+a.channel).localeCompare(b.platform+":"+b.channel,"en"));
  const seal = async doc => {
    validateIndex(doc,repository,now);
    const bytes=Buffer.from(JSON.stringify(doc));
    const raw=serialize({
      schema:1, payload:bytes.toString("base64"),
      signature:sign("sha256",bytes,privateKey).toString("base64"),
    });
    await verifyIndex(raw,repository,now,spki);
    return raw;
  };
  const data={schema:1,repository,serial,issuedAt:issued,expiresAt:issued+365*day,releases};
  const index=await seal(data);
  // This copy describes the immutable release, independent of what the other
  // platforms publish between a failed attempt and its retry.
  const asset=await seal({...data,serial:issued,releases:[entry]});
  return { index,asset };
}

export function checkLegacy(entry, legacy) {
  const {platform, channel, versionName, build, minOS, artifacts, notes}=entry;
  requireThat(isDeepStrictEqual(legacy, {
    schema:2, platform, channel, versionName, versionCode:build, minSdk:minOS, artifacts, notes,
  }),"Android index disagrees with signed release");
}

async function main(dir) {
  const repository=process.env.GITHUB_REPOSITORY;
  const rawKey=process.env.CLOUDTV_UPDATE_KEY_PKCS8;
  delete process.env.CLOUDTV_UPDATE_KEY_PKCS8;
  requireThat(rawKey, "Missing environment secret CLOUDTV_UPDATE_KEY_PKCS8");
  const bytes=Buffer.from(rawKey.trim(),"base64");
  let privateKey;
  try {privateKey=createPrivateKey({key:bytes,format:"der",type:"pkcs8"})}
  finally {bytes.fill(0)}
  const publicKey=createPublicKey(readFileSync(new URL("./cloudtv-update-public.pem",import.meta.url)));
  const entry=JSON.parse(readFileSync(join(dir,"entry.json"),"utf8"));
  requireThat(entry.platform===process.env.CLOUDTV_TARGET && entry.channel===process.env.CLOUDTV_CHANNEL,"Wrong target");
  if(entry.platform.startsWith("android-") && repository==="hongdou9022/MarcoMovie") {
    checkLegacy(entry,JSON.parse(readFileSync(join(dir,"legacy.json"),"utf8")));
  }
  const previous=existsSync("updates/index.json") ? readFileSync("updates/index.json","utf8") : undefined;
  const {index,asset}=await sealIndex({
    repository,entry,previous,privateKey,publicKey,issuedAt:Date.parse(process.env.CLOUDTV_RUN_DATE),
  });
  writeFileSync(join(dir,"index.json"),index);
  writeFileSync(join(dir,"assets","cloudtv-"+entry.channel+".json"),asset);
  console.log("Signed release index SHA-256",createHash("sha256").update(index).digest("hex"));
}

if (process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href) {
  await main(process.argv[2]);
}
