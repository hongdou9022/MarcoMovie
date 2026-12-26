import { request, UA, type QrPoll, type QrStart, type QrState } from "./drive-qr-http";

const ali = "https://passport.aliyundrive.com/newlogin/qrcode";
const pan115 = "https://qrcodeapi.115.com";
const pan123 = "https://login.123pan.com/api/user/qr-code";
const aliHosts = [
  "passport.aliyundrive.com", "auth.aliyundrive.com", "www.aliyundrive.com", "aliyundrive.com",
  "passport.alipan.com", "auth.alipan.com", "www.alipan.com", "alipan.com",
];

type Fields = Record<string, unknown>;
function invalid(): never { throw new Error("invalid_drive_qr_response"); }

function fields(value: unknown): Fields {
  if (!value || typeof value !== "object" || Array.isArray(value)) invalid();
  return value as Fields;
}

function text(value: unknown, max = 2048) {
  if (typeof value !== "string" || !value.trim() || value.length > max ||
      /[\x00-\x1f\x7f]/.test(value)) invalid();
  return value.trim();
}

function sessionField(value: unknown) {
  const id = text(value);
  if (!/^[!-~]+$/.test(id) || /[;\\]|^https?:/i.test(id)) invalid();
  return id;
}

function digits(value: unknown) {
  if (typeof value === "number" && Number.isSafeInteger(value) && value >= 0) return String(value);
  if (typeof value === "string" && /^\d{1,20}$/.test(value)) return value;
  return invalid();
}

// A provider QR is only rendered, never used as an HTTP endpoint or followed by the Worker.
function official(value: unknown, hosts: string[]) {
  const qr = text(value, 4096);
  const url = new URL(qr);
  if (url.protocol !== "https:" || url.username || url.password || url.port ||
      !hosts.includes(url.hostname) || /[\s\\]/.test(qr) ||
      !/^https:\/\/[a-z0-9.-]+(?::443)?(?:[/?#]|$)/i.test(qr)) invalid();
  return qr;
}

async function reply(url: string, options: Parameters<typeof request>[1] = {}) {
  return fields(JSON.parse(await request(url, {
    timeout: 12000, ...options, headers: { "User-Agent": UA, ...options.headers },
  })));
}

function data115(result: Fields) {
  if (result.state !== true && result.state !== 1 && result.state !== "1") invalid();
  return fields(result.data);
}

function headers123(uuid: string) {
  if (!/^[a-f0-9-]{36}$/.test(uuid)) invalid();
  return { loginuuid: uuid, "app-version": "3", platform: "web", Referer: "https://www.123pan.com/" };
}

export async function startPan(drive: string): Promise<QrStart> {
  try {
    if (drive === "ali") {
      const result = await reply(ali + "/generate.do?appName=aliyun_drive&fromSite=52&appEntrance=web" +
        "&_csrf_token=&isMobile=false&lang=zh_CN&returnUrl=&hsbegin=" + Date.now());
      const d = fields(fields(result.content).data);
      return { qr: official(d.codeContent, aliHosts), state: { token: sessionField(d.ck), extra: digits(d.t) } };
    }
    if (drive === "115") {
      const d = data115(await reply(pan115 + "/api/1.0/web/1.0/token/"));
      return {
        qr: official(d.qrcode, ["115.com", "qrcodeapi.115.com"]),
        state: { token: sessionField(d.uid), extra: JSON.stringify({ time: digits(d.time), sign: sessionField(d.sign) }) },
      };
    }
    if (drive === "123") {
      const uuid = crypto.randomUUID();
      const result = await reply(pan123 + "/generate", { headers: headers123(uuid) });
      if (digits(result.code) !== "0") invalid();
      const d = fields(result.data);
      const base = official(d.url, ["yun.123pan.cn"]);
      if (/[?#]/.test(base)) invalid();
      const token = sessionField(d.uniID);
      const qr = base + "?env=production&uniID=" + encodeURIComponent(token) + "&source=123pan&type=login";
      return { qr, state: { token, extra: uuid } };
    }
    return invalid();
  } catch {
    // Network, URL and JSON exceptions may contain a provider URL or response excerpt.
    throw new Error("drive_qr_start_failed");
  }
}

function aliRefreshToken(value: unknown) {
  const binary = atob(text(value, 131072).replace(/-/g, "+").replace(/_/g, "/"));
  const raw = Uint8Array.from(binary, c => c.charCodeAt(0));
  let decoded: string;
  try {
    decoded = new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(raw);
  } catch {
    // Only ASCII keys and credentials are needed. Consume both bytes of a GBK nickname
    // together so a trailing 0x5c cannot escape a quote in runtimes without a GBK codec.
    decoded = binary.replace(/[\x81-\xfe][\x40-\x7e\x80-\xfe]/g, "\uFFFD");
    if (/[\x80-\xff]/.test(decoded)) invalid();
  }
  const root = fields(JSON.parse(decoded));
  const result = fields(root.pds_login_result ?? root);
  const refresh = text(result.refreshToken || result.refresh_token, 1024);
  if (!/^[A-Za-z0-9._~+/=%:-]{16,1024}$/.test(refresh) || /^https?:/i.test(refresh)) invalid();
  return refresh;
}

async function pollAli(token: string, extra: string): Promise<QrPoll> {
  const result = await reply(ali + "/query.do?appName=aliyun_drive&fromSite=52&_bx-v=2.2.3", {
    form: { ck: token, t: digits(extra), appName: "aliyun_drive", appEntrance: "web",
      fromSite: "52", isMobile: "false", lang: "zh_CN" },
  });
  const content = fields(result.content);
  if (content.success === false) invalid();
  const d = fields(content.data);
  if (!d.qrCodeStatus && content.success === true) return { status: "waiting" };
  switch (text(d.qrCodeStatus).toUpperCase()) {
    case "NEW": return { status: "waiting" };
    case "SCANED": case "SCANNED": return { status: "scanned" };
    case "CANCELED": case "CANCELLED": return { status: "cancelled" };
    case "EXPIRED": return { status: "expired" };
    case "CONFIRMED": return { status: "confirmed", credential: aliRefreshToken(d.bizExt) };
    default: return invalid();
  }
}

async function poll115(token: string, extra: string): Promise<QrPoll> {
  const signed = fields(JSON.parse(extra));
  const params = new URLSearchParams({ uid: token, time: digits(signed.time), sign: sessionField(signed.sign) });
  let result: Fields;
  try {
    result = await reply(pan115 + "/get/status/?" + params.toString(), { timeout: 35000 });
  } catch (error) {
    if (error && typeof error === "object" && "name" in error && error.name === "TimeoutError")
      return { status: "waiting" };
    throw error;
  }
  const event = data115(result);
  if (!Object.keys(event).length && digits(result.code) === "0") return { status: "waiting" };
  switch (event.status) {
    case 0: case "0": return { status: "waiting" };
    case 1: case "1": return { status: "scanned" };
    case -1: case "-1": return { status: "expired" };
    case -2: case "-2": return { status: "cancelled" };
    case 2: case "2": break;
    default: return invalid();
  }
  const login = await reply(pan115 + "/app/1.0/web/1.0/login/qrcode/", { form: { account: token } });
  const cookie = fields(data115(login).cookie);
  const names = ["UID", "CID", "SEID"];
  if (cookie.KID != null && cookie.KID !== "") names.push("KID");
  const credential = names.map(name => {
    const value = text(cookie[name], 4096);
    if (!/^[\x21-\x7e]+$/.test(value) || /[;,"\\]/.test(value)) invalid();
    return name + "=" + value;
  }).join("; ");
  if (credential.length > 8192) invalid();
  return { status: "confirmed", credential };
}

async function poll123(token: string, extra: string): Promise<QrPoll> {
  const result = await reply(pan123 + "/result?uniID=" + encodeURIComponent(token),
    { headers: headers123(extra) });
  const d = fields(result.data);
  const code = digits(result.code);
  if (code !== "0" && code !== "200") return invalid();
  const status = code === "200" && d.loginStatus == null ? "3" : digits(d.loginStatus);
  if (status === "3") {
    const credential = text(d.token, 8192);
    if (!/^(?:Bearer )?[A-Za-z0-9._~+/=%:-]{10,}$/i.test(credential) || /^https?:/i.test(credential)) invalid();
    return { status: "confirmed", credential };
  }
  switch (status) {
    case "0": return { status: "waiting" };
    case "1": return { status: "scanned" };
    case "2": return { status: "cancelled" };
    case "4": return { status: "expired" };
    default: return invalid();
  }
}

export async function pollPan(drive: string, state: QrState): Promise<QrPoll> {
  try {
    const token = sessionField(state.token);
    const extra = text(state.extra, 4096);
    switch (drive) {
      case "ali": return await pollAli(token, extra);
      case "115": return await poll115(token, extra);
      case "123": return await poll123(token, extra);
      default: return invalid();
    }
  } catch {
    throw new Error("drive_qr_poll_failed");
  }
}
