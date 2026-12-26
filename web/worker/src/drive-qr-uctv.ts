import { digest, token, type Environ } from "./common";
import { ucTvExchange, ucTvQuery, type QrPoll, type QrStart, type QrState, type UcTvGrant } from "./drive-qr-http";

// UC TV is an additional OAuth grant. No regular UC Cookie or CloudTV client
// identifier is used, and the signing parameters never leave the Worker.
const tv = {
  app_ver:"1.7.2.2", platform:"tv", device_brand:"Xiaomi", device_name:"M2004J7AC",
  device_model:"M2004J7AC", build_device:"M2004J7AC", build_product:"M2004J7AC",
  device_gpu:"Adreno (TM) 550", activity_rect:"{}", channel:"UCTVOFFICIALWEB",
};
const invalid = (): never => { throw Error("invalid_uc_tv_response"); };
function value(field:unknown):string {
  if (typeof field!=="string" || !/^[A-Za-z0-9._~+/=%:-]{1,4096}$/.test(field) || /^https?:/i.test(field)) return invalid();
  return field;
}

// Match the Android client's legacy request identifier. The per-scan device
// identifier is random and stays the same through polling, exchange and renewal.
async function deviceParams(deviceId:string,time:string) {
  if (!/^[a-f0-9]{32}$/.test(deviceId)) return invalid();
  const bytes = new Uint8Array(await crypto.subtle.digest("MD5",new TextEncoder().encode(deviceId+time)));
  const req_id = Array.from(bytes,v=>v.toString(16).padStart(2,"0")).join("");
  return {req_id,device_id:deviceId,...tv};
}

async function get(env:Environ,deviceId:string,path:"/oauth/authorize"|"/oauth/code",params:Record<string,string>) {
  const client = env.UC_TV_CLIENT_ID, sign = env.UC_TV_SIGN_KEY;
  if (!client || !sign) return invalid();
  const time = String(Date.now());
  const query = new URLSearchParams({...await deviceParams(deviceId,time),access_token:"",
    scope:"netdisk",client_id:client,...params});
  const body = await ucTvQuery(path,query,{
    "Accept":"application/json, text/plain, */*",
    "User-Agent":"Mozilla/5.0 (Linux; U; Android 13; zh-cn; M2004J7AC Build/UKQ1.231108.001) AppleWebKit/533.1 (KHTML, like Gecko) Mobile Safari/533.1",
    "x-pan-tm":time,"x-pan-client-id":client,"x-pan-token":await digest("GET&"+path+"&"+time+"&"+sign)
  });
  return JSON.parse(body);
}

function png(input:unknown) {
  if (typeof input!=="string") return invalid();
  const raw=input.trim().replace(/^data:image\/png;base64,/i,"").replace(/[\r\n]/g,"");
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(raw) || raw.length>349970) return invalid();
  const bin=atob(raw);
  if (bin.length<45 || !bin.startsWith("\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR")
      || !bin.endsWith("IEND\xae\x42\x60\x82")) return invalid();
  const view = new DataView(Uint8Array.from(bin.slice(16,24),x=>x.charCodeAt(0)).buffer);
  const width=view.getUint32(0),height=view.getUint32(4);
  if (width!==height || width<96 || width>1024) return invalid();
  return "data:image/png;base64,"+btoa(bin);
}

export async function startUcTv(_drive:string,env:Environ):Promise<QrStart> {
  const deviceId=token().slice(0,32);
  const data=await get(env,deviceId,"/oauth/authorize",{auth_type:"code",qrcode:"1",qr_width:"460",qr_height:"460"});
  if (String(data?.status)!=="0") return invalid();
  return {qrImage:png(data.qr_data),state:{token:value(data.query_token),extra:deviceId}};
}

export async function pollUcTv(_drive:string,state:QrState,env:Environ):Promise<QrPoll> {
  const deviceId=state.extra;
  if (!deviceId) return invalid();
  const data=await get(env,deviceId,"/oauth/code",{query_token:value(state.token)});
  const message=String(data?.error_info??"");
  if (/取消|拒绝|cancel|denied/i.test(message)) return {status:"cancelled"};
  if (["11002","11004"].includes(String(data?.errno)) || /过期|失效|expired/i.test(message))
    return {status:"expired"};
  if (String(data?.errno)==="11003" || /未确认|未扫|等待|wait/i.test(message))
    return {status:"waiting"};
  if (String(data?.status)!=="0" || String(data.errno??0)!=="0") return invalid();
  const code=data.code || data.data?.code;
  if (!code) return {status:"waiting"};
  // Keep only the encrypted one-time grant until the user explicitly saves.
  return {status:"confirmed",ucTv:{deviceId,code:value(code)}};
}

export async function exchangeUcTv(grant:UcTvGrant):Promise<string> {
  const deviceId=grant.deviceId;
  const reply=JSON.parse(await ucTvExchange({
    ...await deviceParams(deviceId,String(Date.now())),code:value(grant.code)
  }));
  const data=reply?.data;
  if (String(reply?.code)!=="200" || !data || String(data.status??0)!=="0" || String(data.errno??0)!=="0")
    return invalid();
  const refresh=value(data.refresh_token??data.refreshToken);
  const access=data.access_token||data.accessToken;
  if (refresh===grant.code || access===grant.code) return invalid();
  const seconds=Number(data.expires_in??data.expiresIn??0);
  const expires=seconds>0 ? Date.now()+seconds*1000 : Number(data.expires_at_ms??data.expiresAtMs??0);
  if (!Number.isSafeInteger(expires) || expires<0) return invalid();
  return JSON.stringify({refresh_token:refresh,access_token:access?value(access):undefined,
    device_id:deviceId,expires_at:expires});
}
