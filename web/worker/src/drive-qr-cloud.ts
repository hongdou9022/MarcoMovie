import { request, UA, type QrPoll, type QrStart, type QrState } from "./drive-qr-http";

// Only the account-bound server session may supply QrState. No QR, return URL,
// cookie or exchange ticket supplied by a browser participates in these requests.
const cas = {
  quark: {
    login: "https://uop.quark.cn", pan: "https://pan.quark.cn", client: "532",
    scan: "https://su.quark.cn/4_eMHBJ",
    style: "&ssb=weblogin&uc_biz_str=S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400",
    member: "https://drive-pc.quark.cn/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true",
  },
  uc: {
    login: "https://api.open.uc.cn", pan: "https://drive.uc.cn", client: "381",
    scan: "https://su.uc.cn/1_n0ZCv", style: "&uc_biz_str=S%3Acustom%7CC%3Atitlebar_fix",
    member: "https://pc-api.uc.cn/1/clouddrive/config?pr=UCBrowser&fr=pc",
  },
} as const;
const passport = "https://passport.baidu.com";
const baiduPan = "https://pan.baidu.com";
type Jar = Record<string, string>;
type Fields = Record<string, unknown>;

function invalid(): never { throw new Error("drive_qr_provider_error"); }

function fields(value: unknown): Fields {
  if (!value || typeof value !== "object" || Array.isArray(value)) invalid();
  return value as Fields;
}

// Baidu Passport wraps its JSON in the exact callback name in the request.
// Never evaluate scripts, use a supplied image URL, or follow a login redirect.
function parse(body: string, callback?: string): Fields {
  let data = body.trim();
  if (callback && !data.startsWith("{")) {
    const prefix = callback + "(";
    if (data.endsWith(";")) data = data.slice(0, -1).trimEnd();
    if (!data.startsWith(prefix) || !data.endsWith(")")) invalid();
    data = data.slice(prefix.length, -1);
  }
  return fields(JSON.parse(data));
}

function token(value: unknown): string {
  if (typeof value !== "string" || !/^[!-~]{1,4096}$/.test(value)
      || value.includes(";") || /^https?:/i.test(value)) invalid();
  return value;
}

function code(value: unknown): string {
  if (typeof value !== "number" && typeof value !== "string") invalid();
  return String(value);
}

function headers(pan: string) {
  return { "User-Agent": UA, Referer: pan + "/" };
}

function confirmed(cookies: Jar, names: string[]): QrPoll {
  const credential = names.filter(name => cookies[name])
    .map(name => name + "=" + token(cookies[name])).join("; ");
  if (credential.length < 10 || credential.length > 8192) invalid();
  return { status: "confirmed", credential };
}

function members(result: Fields): Fields {
  return fields(fields(result.data).members);
}

async function startCas(drive: keyof typeof cas): Promise<QrStart> {
  const provider = cas[drive];
  const result = parse(await request(provider.login + "/cas/ajax/getTokenForQrcodeLogin?client_id="
    + provider.client + "&v=1.2&request_id=" + Date.now(),
    { headers: { ...headers(provider.pan), Origin: provider.pan } }));
  if (code(result.status) !== "2000000") invalid();
  const id = token(members(result).token);
  const qr = provider.scan + "?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token="
    + encodeURIComponent(id) + "&client_id=" + provider.client + provider.style;
  return { qr, state: { token: id, extra: drive } };
}

async function pollCas(drive: keyof typeof cas, state: QrState): Promise<QrPoll> {
  if (state.extra !== drive) invalid();
  const provider = cas[drive];
  const loginHeaders = { ...headers(provider.pan), Origin: provider.pan };
  const result = parse(await request(provider.login + "/cas/ajax/getServiceTicketByQrcodeToken?client_id="
    + provider.client + "&v=1.2&token=" + encodeURIComponent(token(state.token))
    + "&request_id=" + Date.now(), { headers: loginHeaders }));
  switch (code(result.status)) {
    case "50004001": return { status: "waiting" };
    case "50004002": return { status: "expired" };
    case "2000000": break;
    default: invalid();
  }
  const ticket = members(result).service_ticket;
  if (!ticket) return { status: "waiting" };
  const st = encodeURIComponent(token(ticket));
  const cookies: Jar = {};
  const options = { headers: headers(provider.pan), cookies };
  if (drive === "quark") {
    await request(provider.pan + "/account/info?st=" + st + "&lw=scan", options);
  }
  if (!cookies.__pus && !cookies.__puus) {
    const product = drive === "uc" ? "UCBrowser" : "ucpro";
    const info = parse(await request(provider.pan + "/account/mobileinfo?pr=" + product
      + "&fr=h5&st=" + st, options));
    const pus = info.data && fields(info.data).__pus;
    if (pus) cookies.__pus = token(pus);
  }
  if (!cookies.__pus && !cookies.__puus) invalid();

  // Keep the separate drive session cookie if the provider issues one.
  const account = parse(await request(provider.member,
    { headers: { ...loginHeaders, Accept: "application/json" }, cookies }));
  if ((account.code != null && code(account.code) !== "0")
      || (account.status != null && code(account.status) !== "200")
      || (!cookies.__pus && !cookies.__puus)
      || cookies.__pus === ticket || cookies.__puus === ticket) invalid();
  return confirmed(cookies, drive === "uc" ? ["__pus", "__puus", "__pugs", "uid"] : ["__pus", "__puus"]);
}

async function startBaidu(): Promise<QrStart> {
  const now = Date.now();
  const gid = crypto.randomUUID().toUpperCase();
  const cb = "tangram_guid_" + now;
  const cookies: Jar = {};
  const response = await request(passport + "/v2/api/getqrcode?lp=pc&qrloginfrom=pc&gid=" + gid
    + "&callback=" + cb + "&apiver=v3&tt=" + now + "&tpl=netdisk&logPage=traceId:pc_loginv5_"
    + now + ",logPage:loginv5&_=" + now, { headers: headers(baiduPan), cookies });
  const result = parse(response, cb);
  const sign = token(result.sign);
  const seconds = Number(result.time ?? Math.floor(now / 1000));
  if (!Number.isSafeInteger(seconds) || seconds <= 0) invalid();
  const qr = "https://wappass.baidu.com/wp/?qrlogin&t=" + seconds + "&error=0&sign="
    + encodeURIComponent(sign) + "&cmd=login&lp=pc&adapter=3&qrloginfrom=pc";
  return { qr, state: { token: sign, extra: gid, cookies } };
}

async function pollBaidu(state: QrState): Promise<QrPoll> {
  if (!state.extra || !/^[A-F0-9]{8}(?:-[A-F0-9]{4}){3}-[A-F0-9]{12}$/.test(state.extra)) invalid();
  const now = Date.now();
  const cb = "tangram_guid_" + now;
  const cookies: Jar = { ...state.cookies };
  const options = { headers: headers(baiduPan), cookies };
  const url = passport + "/channel/unicast?channel_id=" + encodeURIComponent(token(state.token))
    + "&gid=" + state.extra + "&tpl=netdisk&_sdkFrom=1&callback=" + cb
    + "&apiver=v3&tt=" + now + "&_=" + now;
  let body: string;
  try {
    body = await request(url, { ...options, timeout: 8000 });
  } catch (error) {
    if ((error instanceof Error || error instanceof DOMException) && error.name === "TimeoutError")
      return { status: "waiting" };
    invalid();
  }
  const result = parse(body, cb);
  if (code(result.errno) === "1") return { status: "waiting" };
  if (code(result.errno) !== "0") invalid();
  if (!result.channel_v) return { status: "waiting" };
  const channel = typeof result.channel_v === "string" ? parse(result.channel_v) : fields(result.channel_v);
  switch (code(channel.status)) {
    case "1": return { status: "scanned" };
    case "2": return { status: "expired" };
    case "0": break;
    default: invalid();
  }
  if (!channel.v) return { status: "waiting" };
  const ticket = token(channel.v);
  const at = Date.now();
  // Only a fresh session from this exchange may be saved. The one-use QR
  // ticket and any initial Passport tracking cookies are not drive credentials.
  for (const key of ["BDUSS", "STOKEN", "PTOKEN"]) delete cookies[key];
  const exchange = parse(await request(passport + "/v3/login/main/qrbdusslogin?v=" + at
    + "&bduss=" + encodeURIComponent(ticket) + "&u=" + encodeURIComponent(baiduPan + "/disk/home")
    + "&loginVersion=v4&qrcode=1&tpl=netdisk&apiver=v3&tt=" + at, options));
  if (exchange.errno != null && code(exchange.errno) !== "0") invalid();
  const session = exchange.data && fields(exchange.data).session;
  if (session) {
    for (const key of ["bduss", "stoken", "ptoken"]) {
      const value = fields(session)[key];
      if (value) cookies[key.toUpperCase()] = token(value);
    }
  }
  if (!cookies.BDUSS || cookies.BDUSS === ticket || cookies.BDUSS.length < 12) invalid();
  const verify = parse(await request(baiduPan
    + "/rest/2.0/membership/user/info?method=query&clienttype=0&app_id=250528&web=1", options));
  if (code(verify.errno) !== "0" || !cookies.BDUSS || cookies.BDUSS === ticket
      || cookies.BDUSS.length < 12) invalid();
  return confirmed(cookies, ["BDUSS", "STOKEN", "PTOKEN"]);
}

export async function startCloud(drive: string): Promise<QrStart> {
  try {
    if (drive === "quark" || drive === "uc") return await startCas(drive);
    if (drive === "baidu") return await startBaidu();
  } catch {
    // Discard provider URLs, response bodies and JSON parser messages.
  }
  return invalid();
}

export async function pollCloud(drive: string, state: QrState): Promise<QrPoll> {
  try {
    if (drive === "quark" || drive === "uc") return await pollCas(drive, state);
    if (drive === "baidu") return await pollBaidu(state);
  } catch {
    // Only non-sensitive errors may leave the adapter.
  }
  return invalid();
}
