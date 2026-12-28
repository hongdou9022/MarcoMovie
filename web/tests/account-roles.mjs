import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { kinds } from "../worker/src/domain.mjs";

export async function checkRoles({api,db,login,pw,admin,member,viewer,phone}) {
  const drives="me/drive-settings";
  const owner=(await api("me",admin)).data;
  assert.equal(owner.role,"admin");
  assert.equal((await api("me",phone)).data.role,"vip");
  const username="owner",installationId="old-install";
  await api("auth/login",null,{username,password:pw+"x",clientKind:"android_tv",installationId},"POST",401);
  for (const clientKind of kinds) {
    const reject=await api("auth/login",null,{username,password:pw,clientKind,installationId},"POST",403);
    assert.equal(reject.data.error,"vip_required");
    assert.equal(reject.headers.has("set-cookie"),false);
    assert.equal("accessToken" in reject.data,false);
  }
  assert.deepEqual((await api("me/devices",admin)).data,[]);
  await api("me/media-settings",admin);
  await api(drives,admin,undefined,"GET",403);
  await api(drives+"/device",admin,undefined,"GET",403);
  await api(drives,admin,{revision:0,drives:{uc:null}},"PATCH",403);
  for(const action of ["start","poll","save","cancel"]) {
    const r=await api(drives+"/qr/"+action,admin,{},"POST",403);
    assert.equal(r.data.error,"vip_required");
  }
  // Cookies and native tokens cannot switch channels on access or refresh.
  for(const browser of [admin,member]) {
    const cookies=Object.fromEntries(browser.Cookie.split("; ").map(v=>v.split("=")));
    await api("me",cookies["__Host-ct-session"],undefined,"GET",401);
    await api("auth/refresh",null,{refreshToken:cookies["__Host-ct-refresh"]},"POST",401);
    await api("me",browser);
  }
  const native=await login("primary","windows");
  const otherPlatform=await login("primary","ios_phone");
  for(const path of [drives+"/device","me/media-settings/device","me/series-schedule"]){
    await api(path,otherPlatform.accessToken,undefined,"GET",200);
    await api(path,{Cookie:"__Host-ct-session="+otherPlatform.accessToken},undefined,"GET",401);
  }
  await api("me",{Cookie:"__Host-ct-session="+native.accessToken},undefined,"GET",401);
  await api("auth/refresh",{Origin:admin.Origin,Cookie:"__Host-ct-refresh="+native.refreshToken},{},"POST",401);
  assert.deepEqual((await api(drives+"/device",native.accessToken)).data.drives,{});
  const updated=(await api("auth/refresh",null,{refreshToken:native.refreshToken})).data;
  const denied=async()=>{
    await api("me",updated.accessToken,undefined,"GET",401);
    await api(drives+"/device",updated.accessToken,undefined,"GET",401);
    await api("auth/refresh",null,{refreshToken:updated.refreshToken},"POST",401);
  };
  // Exercise both a mismatched owner and a legacy, still active administrator device.
  const other=(await api("me",viewer)).data;
  await db.prepare("UPDATE devices SET user_id=? WHERE id=?").bind(other.id,native.deviceId).run();
  await denied();
  await db.prepare("UPDATE devices SET user_id=? WHERE id=?").bind(owner.id,native.deviceId).run();
  await db.prepare("UPDATE sessions SET user_id=? WHERE device_id=?").bind(owner.id,native.deviceId).run();
  await denied();
  const sql=await readFile("migrations/0014_admin_web_only.sql","utf8");
  await db.exec(sql.split(/\r?\n/).filter(l=>l && !l.startsWith("--")).join("\n"));
  assert.equal((await api("me/devices",admin)).data[0].revoked,1);
  const row=await db.prepare("SELECT COUNT(*) AS active FROM sessions WHERE device_id=? AND revoked=0").bind(native.deviceId).first();
  assert.equal(row.active,0);
  await api("me",phone);
  await api("me",member);
  console.log("PASS VIP-only devices, Web-only administrator, owner binding, channel separation and upgrade");
  return otherPlatform.accessToken;
}
