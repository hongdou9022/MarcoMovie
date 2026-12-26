import assert from "node:assert/strict";
import { fixture, uid } from "./library-harness.mjs";

const f = await fixture({deferIdentity:true});
try {
  const [first, second] = await Promise.all([f.user(), f.user()]);
  const mobile = await f.device(first), other = await f.device(first, "android_pad");
  const tv = await f.device(second, "android_tv"), outsider = await f.device(second, "android_tv");
  const post = (d, path, body={}) => f.request("/api/v2/"+path, "POST", body, d);
  const get = (d, path) => f.request("/api/v2/"+path, "GET", undefined, d);
  const clientId = uid();
  const grant = async () => {
    const r = await post(tv, "lan-pair-tickets", {clientId});
    assert.equal(r.status, 200);
    assert.equal(r.data.tvId, tv.id);
    return {tvId: tv.id, code:r.data.code};
  };
  const film = {kind:"vod",lineId:uid(),vodId:"123",title:"电影",positionMs:0};
  const send = (d, page=film, messageId=uid()) => post(d,"pushes",{messageId, targetDeviceId:tv.id,page});
  assert.equal((await send(mobile)).status,403);
  assert.equal((await post(mobile,"lan-pair-tickets",{clientId})).status,403);
  const ordinary = await post(tv,"pair-tickets");
  assert.equal((await post(mobile,"pairs",{code:ordinary.data.code})).status,409);
  const local = await f.device(second);
  const pair = await post(local,"pairs",{code:ordinary.data.code});
  assert.equal((await post(tv,"pairs/"+pair.data.id+"/confirm",{accept:true})).status,200);
  assert.equal((await send(local)).status,403);
  const g = await grant();
  assert.equal((await post(mobile,"lan-pairs",{...g,tvId:outsider.id})).status,409);
  assert.equal((await post(tv,"lan-pairs",g)).status,403);
  const trial = await Promise.all([post(mobile,"lan-pairs",g),post(mobile,"lan-pairs",g)]);
  assert.deepEqual(trial.map(r=>r.status).sort(),[200,409]);
  assert.equal((await post(other,"lan-pairs",g)).status,409);
  assert.equal((await get(tv,"lan-pairs")).data[0].clientId,clientId);
  assert.equal((await get(mobile,"pairs")).data[0].tv_id,tv.id);
  assert.equal((await send(other)).status,403);
  assert.equal((await send(mobile,film,"invalid id")).status,400);
  const legacy = {messageId:uid(),targetDeviceId:tv.id,publishedRevision:1,
    lineId:uid(),vodId:"12",groupId:"group",episodeId:"3",positionMs:1};
  assert.equal((await post(mobile,"pushes",legacy)).status,403);
  assert.equal((await post(local,"pushes",legacy)).status,200);
  const priority = uid();
  assert.equal((await send(mobile,film,priority)).status,200);
  for (const mid of [priority,legacy.messageId]) {
    const msg = (await post(tv,"pushes/claim")).data.message;
    assert.equal(msg.messageId,mid);
    assert.equal((await post(tv,"pushes/"+mid+"/ack",{lease:msg.lease,status:"rejected"})).status,200);
  }
  for (const page of [{kind:"command"}, {...film,headers:{}}, {...film,url:"file:///a"}, {kind:"url",url:"https://example.test/"},
    {kind:"search",query:""}, {kind:"vod",lineId:"a",vodId:"b",title:"c",episodeId:"e"}]) {
    assert.equal((await send(mobile,page)).status,400);
  }
  for (const page of [film,{kind:"vod",lineId:uid(),vodId:"123",title:"电影",groupId:"高清",episodeId:"第 3 集",positionMs:8000}]) {
    const mid = uid();
    assert.equal((await send(mobile,page,mid)).status,200);
    assert.equal((await send(mobile,page,mid)).status,200);
    assert.equal((await post(outsider,"pushes/claim")).data.message,null);
    const msg = (await post(tv,"pushes/claim")).data.message;
    assert.deepEqual(msg.page,page);
    assert.ok(Math.abs(msg.expiresAt-Date.now()-86400000)<10000);
    assert.equal((await post(tv,"pushes/claim")).data.message,null);
    const ack = {lease:msg.lease,status:"opened"};
    assert.equal((await post(outsider,"pushes/"+mid+"/ack",ack)).status,409);
    assert.equal((await post(tv,"pushes/"+mid+"/ack",ack)).status,200);
    assert.equal((await get(mobile,"pushes/"+mid)).data.status,"opened");
    assert.equal((await f.db.prepare("SELECT payload FROM pushes WHERE id=?").bind(mid).first()).payload,null);
  }
  const previous = uid(), latest = uid();
  await send(mobile,film,previous);
  await send(mobile,{...film,positionMs:31000}, latest);
  await send(mobile,film,previous);
  assert.equal((await get(mobile,"pushes/"+previous)).data.status,"replaced");
  assert.equal((await post(tv,"pushes/claim")).data.message.messageId,latest);
  assert.equal((await post(tv,"pushes/claim")).data.message,null);
  assert.equal((await get(mobile,"lan-pairs")).data[0].tvId,tv.id);
  // Replace an in-flight page from another account, even on a different pair.
  const localId = uid();
  const ticket = await post(tv,"lan-pair-tickets",{clientId:localId});
  assert.equal((await post(local,"lan-pairs",{code:ticket.data.code,tvId:tv.id})).status,200);
  assert.equal((await send(local)).status,200);
  const old = (await post(tv,"pushes/claim")).data.message;
  const newest = uid();
  assert.equal((await send(mobile,film,newest)).status,200);
  assert.equal((await post(tv,"pushes/"+old.messageId+"/renew",{lease:old.lease})).status,409);
  assert.equal((await post(tv,"pushes/claim")).data.message.messageId,newest);
  assert.equal((await f.request("/api/v2/lan-pairs/"+localId,"DELETE",undefined,tv)).status,200);
  assert.equal((await post(other,"lan-pairs",await grant())).status,200);
  assert.equal((await send(mobile)).status,403);
  assert.equal((await post(tv,"pushes/claim")).data.message,null);
  assert.equal((await send(other)).status,200);
  const pending=await grant();
  const unlink = d=>f.request("/api/v2/lan-pairs/"+clientId,"DELETE",undefined,d);
  assert.equal((await unlink(outsider)).status,200);
  assert.equal((await unlink(tv)).status,200);
  assert.equal((await post(other,"lan-pairs",pending)).status,409);
  assert.equal((await send(other)).status,403);
  assert.equal((await post(tv,"pushes/claim")).data.message,null);
  const expired=await grant();
  await f.db.prepare("UPDATE lan_pair_tickets SET expires_at=0").run();
  assert.equal((await post(mobile,"lan-pairs",expired)).status,409);
  assert.equal((await post(mobile,"lan-pairs",await grant())).status,200);
  const id=(await get(mobile,"pairs")).data[0].id;
  assert.equal((await f.request("/api/v2/pairs/"+id,"DELETE",undefined,mobile)).status,200);
  assert.deepEqual((await get(tv,"lan-pairs")).data,[]);
  console.log("PASS cross-account LAN grants, offline pages, receipts, revocation and legacy isolation",f.metrics.length,"requests");
} finally {await f.close();}
