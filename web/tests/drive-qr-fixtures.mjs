import assert from "node:assert/strict";
import { randomBytes, createHash } from "node:crypto";
import QRCode from "qrcode";

const tvQr=await QRCode.toDataURL("CloudTV synthetic UC TV test only",{width:460});
const access=randomBytes(24).toString("hex");
let tvDevice,starts=0,exchanges=0;
const hash=(algorithm,text)=>createHash(algorithm).update(text).digest("hex");

// Only the Miniflare or Go outbound mock is used here. Never create a live provider session.
const secret = randomBytes(24).toString("hex");
const exchange = randomBytes(18).toString("hex");
const fixture = "scan-fixture";
const issued = {
  quark:"__pus="+secret+"; __puus="+secret,
  uc:"__pus="+secret+"; __puus="+secret,
  baidu:"BDUSS="+secret,
  ali:secret,
  "115":"UID=1; CID=2; SEID="+secret,
  "123":secret,
};
let mode = "approved", resume, started;
export async function provider(req) {
  const u=new URL(req.url), path=u.pathname;
  const reply = (data,cookie) => Response.json(data,cookie?{headers:{"Set-Cookie":cookie+"; Secure; Path=/"}}:undefined);
  if (u.protocol!=="https:" || req.headers.has("authorization") || req.headers.get("cookie")?.includes("__Host-ct"))
    throw Error("Unexpected QR transport");
  if(mode==="redirect") return new Response(null,{status:302,headers:{location:"https://redirect.example.invalid/"}});
  if(mode==="bad") return new Response("unavailable "+secret,{status:503});
  if (u.hostname==="open-api-drive.uc.cn") {
    const device=u.searchParams.get("device_id"),tm=req.headers.get("x-pan-tm");
    assert.equal(req.method,"GET");
    assert.equal(req.headers.get("x-pan-client-id"),"fixture-tv");
    assert.equal(req.headers.get("x-pan-token"),hash("sha256","GET&"+path+"&"+tm+"&test-qr-sign"));
    assert.match(device,/^[a-f0-9]{32}$/);
    assert.equal(u.searchParams.get("req_id"),hash("md5",device+tm));
    assert.equal(req.headers.has("cookie"),false);
    if (path==="/oauth/authorize") {
      starts++;tvDevice=device;
      const qr_data=mode==="invalid-png"?"data:text/html;base64,ZmFrZQ==":tvQr.split(",")[1];
      return reply({status:0,query_token:fixture,qr_data});
    }
    assert.equal(path,"/oauth/code");
    assert.equal(device,tvDevice);
    assert.equal(u.searchParams.get("query_token"),fixture);
    if (mode==="transient-tv") {
      mode="pending-tv";
      return new Response(null,{status:503});
    }
    if (mode==="pending-tv")return Response.json({status:1,errno:11003},{status:400});
    if (mode==="expired-tv")return Response.json({status:1,errno:11004},{status:400});
    return reply({status:0,data:{code:exchange}});
  }
  if (u.hostname==="api.extscreen.com") {
    exchanges++;
    assert.equal(path,"/ucdrive/token");assert.equal(req.method,"POST");assert.equal(u.search,"");
    assert.ok(!req.headers.has("cookie")&&!req.headers.has("x-pan-token"));
    assert.match(req.headers.get("content-type"),/^application\/json/);
    const body=await req.json();
    assert.equal(body.device_id,tvDevice);assert.equal(body.code,exchange);
    assert.equal(JSON.stringify(body).includes(secret),false);
    if(mode==="bad-exchange")return reply({code:500,message:secret});
    return reply({code:200,data:{status:0,errno:0,refresh_token:secret,access_token:access,expires_in:3600}});
  }
  switch(path) {
    case "/cas/ajax/getTokenForQrcodeLogin":return reply({status:2000000,data:{members:{token:fixture}}});
    case "/cas/ajax/getServiceTicketByQrcodeToken":
      return mode==="waiting"?reply({status:50004001}):reply({status:2000000,data:{members:{service_ticket:exchange}}});
    case "/account/info":return reply({data:{}},"__pus="+secret);
    case "/account/mobileinfo":return reply({data:{__pus:secret}});
    case "/1/clouddrive/config":case "/1/clouddrive/member":
      assert.ok(req.headers.get("cookie")?.includes("__pus="+secret));
      return reply({status:200,code:0},"__puus="+secret);
    case "/v2/api/getqrcode":return new Response(u.searchParams.get("callback")+
      "("+JSON.stringify({sign:fixture,time:1700000000})+");");
    case "/channel/unicast":return reply({errno:0,channel_v:{status:0,v:exchange}});
    case "/v3/login/main/qrbdusslogin":return reply({data:{session:{bduss:secret}}});
    case "/rest/2.0/membership/user/info":return reply({errno:0,uk:123});
    case "/newlogin/qrcode/generate.do":return reply({content:{data:{
      codeContent:mode==="wrong-host"?"https://redirect.example.invalid/":"https://passport.aliyundrive.com/scan/fixture",
      ck:fixture,t:123}}});
    case "/newlogin/qrcode/query.do": {
      assert.equal(req.method,"POST");
      assert.match(req.headers.get("content-type"),/^application\/x-www-form-urlencoded/);
      const form=new URLSearchParams(await req.text());
      assert.equal(form.get("ck"),fixture);
      assert.equal(form.get("t"),"123");
      return reply({content:{data:{qrCodeStatus:mode==="scanned"?"SCANED":"CONFIRMED",
        bizExt:btoa(JSON.stringify({pds_login_result:{refreshToken:secret}}))}}});
    }
    case "/api/1.0/web/1.0/token/":return reply({state:1,data:{qrcode:"https://115.com/scan/fixture",uid:fixture,time:123,sign:fixture}});
    case "/get/status/":
      if(mode==="delayed")await new Promise(resolve=>{resume=resolve;started()});
      return reply({state:true,data:{status:2}});
    case "/app/1.0/web/1.0/login/qrcode/": {
      assert.equal(req.method,"POST");
      assert.match(req.headers.get("content-type"),/^application\/x-www-form-urlencoded/);
      assert.equal(new URLSearchParams(await req.text()).get("account"),fixture);
      return reply({state:1,data:{cookie:{UID:"1",CID:"2",SEID:secret}}});
    }
    case "/api/user/qr-code/generate":return reply({code:0,data:{uniID:fixture,url:"https://yun.123pan.cn/wx-app-login.html"}});
    case "/api/user/qr-code/result":return mode==="denied"?reply({code:0,data:{loginStatus:2}}):reply({code:200,data:{token:secret}});
    default: return new Response(null,{status:403});
  }
}

function masked(raw) {
  for (const v of [secret,exchange,access])assert.ok(!raw.includes(v),"QR secret in response or plaintext storage");
}
export async function checkQr({api,web,viewer,member,db,pad}) {
  const base="me/drive-settings", qr=base+"/qr/", device=base+"/device";
  const post=async (action,body,status=200,auth=viewer)=>{
    const res=await api(qr+action,auth,body,"POST",status);
    masked(res.raw);assert.match(res.headers.get("Cache-Control"),/no-store/);
    return res.data;
  };
  const start=async (drive,revision)=>(await post("start",{drive,revision})).id;
  const status=async(id,expected,auth)=>assert.deepEqual(await post("poll",{id},200,auth),{status:expected});
  const unlock=async id=>db.prepare("UPDATE drive_qr_sessions SET next_poll=0 WHERE id=?").bind(id).run();
  const revision = () => api(base,viewer).then(r=>r.data.revision);
  let rev=await revision();
  const input={drive:"uc",revision:rev}, otherBrowser=await web("viewer");
  await post("start",input,401,null);
  await post("start",input,403,pad);
  await post("start",input,403,{...viewer,"X-CSRF-Token":""});
  await post("start",{...input,drive:"189"},400);
  await post("start",{...input,url:"invalid"},400);
  await post("start",{...input,revision:rev+1},409);
  const first=await start("quark",rev);
  await status(first,"expired",member);
  await status(first,"expired",otherBrowser);
  await post("save",{id:first},410);
  await post("cancel",{id:first},200,otherBrowser);
  mode="waiting";
  await status(first,"waiting");
  await post("cancel",{id:first});
  await status(first,"expired");
  mode="scanned";
  const ali=await start("ali",rev);
  await status(ali,"scanned");
  await unlock(ali);
  mode="approved";
  await status(ali,"confirmed");
  await post("cancel",{id:ali});
  await post("save",{id:ali},410);
  assert.equal(await revision(),rev);

  mode="delayed";
  const slow=await start("115",rev);
  const ready=new Promise(resolve=>{started=resolve});
  const late=status(slow,"expired");
  await ready;
  try{
    await post("cancel",{id:slow});
    const next=await start("123",rev);
    mode="denied";
    await status(next,"cancelled");
  }finally{resume()}
  await late;
  await post("save",{id:slow},410);
  mode="approved";
  const expired=await start("uc",rev);
  await db.prepare("UPDATE drive_qr_sessions SET expires_at=0 WHERE id=?").bind(expired).run();
  await status(expired,"expired");
  await post("save",{id:expired},410);
  for(mode of ["wrong-host","redirect","bad"])await post("start",{drive:"ali",revision:rev},502);
  mode="approved";
  const stale=await start("baidu",rev);
  await status(stale,"confirmed");
  await api(base,viewer,{revision:rev,drives:{uc:null}},"PATCH");
  await post("save",{id:stale},409);
  rev++;

  const expected={...(await api(device,pad)).data.drives};
  for (const [drive,value] of Object.entries(issued)){
    const id=await start(drive,rev);
    assert.match(id,/^[a-f0-9]{64}$/);
    const pending=async()=>JSON.stringify((await db.prepare("SELECT * FROM drive_qr_sessions WHERE id=?").bind(id).first()));
    assert.ok(!(await pending()).includes(fixture));
    await status(id,"confirmed");
    await status(id,"confirmed");
    masked(await pending());
    await post("save",{id},410,otherBrowser);
    assert.deepEqual((await api(device,pad)).data.drives,expected);
    const saved=await post("save",{id});
    assert.equal(saved.revision,++rev);
    assert.deepEqual(saved.drives[drive],{configured:true});
    await post("save",{id},410);
    expected[drive]=value;
    assert.deepEqual((await api(device,pad)).data.drives,expected);
  }
  assert.equal(await db.prepare("SELECT COUNT(*) n FROM drive_qr_sessions").first("n"),0);
  console.log("PASS six QR flows, login and CSRF binding, delayed cancel, expiry, conflict, redaction and explicit single-use save");
}

export async function checkQrBrowser({page,dialog,click,api,phone}) {
  const get=async()=>(await api("me/drive-settings/device",phone)).data;
  const initial=await get();
  assert.equal(await page.locator("[data-drive] .scan-action").count(),7);
  await click("扫码替换 夸克网盘");
  await dialog.locator("canvas:visible").waitFor();
  assert.ok(await dialog.getByRole("button",{name:"确认替换"}).isDisabled());
  await click("手动填写",dialog);
  assert.equal(await dialog.locator("input[type=password]").inputValue(),"");
  await click("取消",dialog);
  await click("扫码添加 UC 网盘");
  await dialog.locator("canvas:visible").waitFor();
  assert.equal(await dialog.evaluate(el=>el.scrollWidth>el.clientWidth+1),false);
  await dialog.getByText("授权成功，待保存",{exact:true}).waitFor();
  assert.equal(await dialog.locator("canvas:visible").count(),0);
  assert.deepEqual(await get(),initial);
  await click("确认保存",dialog);
  await dialog.waitFor({state:"hidden"});
  assert.equal((await get()).drives.uc,issued.uc);
  const count=starts, before=exchanges;
  await click("扫码添加 UC TV 多端加速");
  await dialog.locator(".scan-disclosure").filter({hasText:"api.extscreen.com"}).waitFor();
  assert.equal(starts,count);
  await click("同意并获取二维码",dialog);
  await dialog.locator("canvas:visible").waitFor();
  assert.equal(starts,count+1);
  assert.equal(await dialog.evaluate(el=>el.scrollWidth>el.clientWidth+1),false);
  assert.equal(await dialog.locator("canvas").evaluate(c=>c.width),Buffer.from(tvQr.split(",")[1],"base64").readUInt32BE(16));
  await dialog.getByText("授权成功，待保存",{exact:true}).waitFor();
  assert.equal(exchanges,before);
  assert.ok(!(await get()).drives.uc_tv);
  await click("确认保存",dialog);
  await dialog.waitFor({state:"hidden"});
  assert.equal(exchanges,before+1);
  const saved=(await get()).drives;
  assert.equal(saved.uc,issued.uc);
  assert.equal(JSON.parse(saved.uc_tv).device_id,tvDevice);
  await click("扫码替换 UC TV 多端加速");
  await click("取消",dialog);
  assert.equal(starts,count+1);
  assert.deepEqual((await get()).drives,saved);
  masked(await page.content());
  masked(await page.evaluate(()=>JSON.stringify([localStorage,sessionStorage])));
  console.log("PASS browser QR, manual fallback, UC TV disclosure and mobile-width explicit save");
}

export async function checkUcTv({api,member,phone,tv}) {
  const base="me/drive-settings",qr=base+"/qr/";
  const read=async(auth=phone)=>(await api(base+"/device",auth)).data;
  const initial=await read(),before=exchanges;
  const post=async(action,body,code=200)=>{
    const r=await api(qr+action,member,body,"POST",code);masked(r.raw);
    assert.ok(!r.raw.includes(fixture));return r.data;
  };
  const input={drive:"uc_tv",revision:initial.revision};
  await post("start",input,400);
  await post("start",{...input,acceptExchange:false},400);
  await post("start",{...input,drive:"uc",acceptExchange:true},400);
  input.acceptExchange=true;
  mode="invalid-png";
  await post("start",input,502);
  mode="transient-tv";
  const pending=await post("start",input);
  assert.deepEqual(Object.keys(pending).sort(),["expiresAt","id","qrImage"]);
  assert.equal(pending.qrImage,tvQr);
  assert.deepEqual(await post("poll",{id:pending.id}),{status:"waiting"});
  await post("cancel",{id:pending.id});
  mode="expired-tv";
  const expired=await post("start",input);
  assert.deepEqual(await post("poll",{id:expired.id}),{status:"expired"});
  mode="approved";
  async function confirmed(){
    const {id}=await post("start",input);
    assert.deepEqual(await post("poll",{id}),{status:"confirmed"});
    return {id};
  }
  const cancelled=await confirmed();
  await post("cancel",cancelled);
  await post("save",cancelled,410);
  assert.equal(exchanges,before);
  mode="bad-exchange";
  assert.equal((await post("save",await confirmed(),502)).error,"qr_exchange_failed");
  assert.deepEqual(await read(),initial);
  mode="approved";
  const stale=await confirmed();
  await api(base,member,{revision:input.revision,drives:{uc:"__pus="+secret}},"PATCH");
  await post("save",stale,409);
  assert.equal(exchanges,before+1);
  input.revision++;
  const ready=await confirmed();
  const time=Date.now();
  assert.equal(exchanges,before+1);
  const saved=await post("save",ready);
  await post("save",ready,410);
  assert.equal(exchanges,before+2);
  assert.equal(saved.drives.uc_tv.configured,true);
  const profile=await read(), bundle=JSON.parse(profile.drives.uc_tv);
  assert.equal(profile.drives.uc,"__pus="+secret);
  assert.equal(bundle.refresh_token,secret);assert.equal(bundle.access_token,access);
  assert.equal(bundle.device_id,tvDevice);
  assert.ok(bundle.expires_at>=time+3600000 && bundle.expires_at<=Date.now()+3600000);
  assert.deepEqual(await read(tv),profile);
  const manual={refresh_token:secret,expires_at_ms:bundle.expires_at};
  await api(base,member,{revision:profile.revision,drives:{uc_tv:JSON.stringify(manual)}},"PATCH");
  assert.equal(JSON.parse((await read()).drives.uc_tv).expires_at,manual.expires_at_ms);
  console.log("PASS UC TV image, consent, delayed exchange, conflicts, retry safety and device token fields");
}
