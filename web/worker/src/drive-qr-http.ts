// Shared by the user-initiated QR flows. No arbitrary target, proxy or redirect.
export type QrState = { token: string; extra?: string; cookies?: Record<string, string> };
export type QrStart = { state: QrState } & ({ qr: string } | { qrImage: string });
export type UcTvGrant = { code: string; deviceId: string };
export type QrPoll =
  | { status: "waiting" | "scanned" | "cancelled" | "expired" }
  | { status: "confirmed"; credential: string }
  | { status: "confirmed"; ucTv: UcTvGrant };

export const UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
const hosts = new Set([
  "uop.quark.cn", "pan.quark.cn", "drive-pc.quark.cn",
  "api.open.uc.cn", "drive.uc.cn", "pc-api.uc.cn",
  "passport.baidu.com", "pan.baidu.com", "passport.aliyundrive.com",
  "qrcodeapi.115.com", "login.123pan.com",
]);
const maxBytes = 512 * 1024;

function updateJar(headers: Headers, jar: Record<string, string>) {
  for (const line of headers.getAll("Set-Cookie")) {
    const pair = line.split(";", 1)[0], i = pair.indexOf("=");
    if (i < 1 || i > 80 || pair.length > 8192) continue;
    const name = pair.slice(0, i).trim(), value = pair.slice(i + 1).trim();
    if (!/^[a-zA-Z0-9_.-]+$/.test(name) || name in Object.prototype || /[^\x21-\x7e]/.test(value)) continue;
    if (!value || /;\s*max-age\s*=\s*0(?:;|$)/i.test(line)) delete jar[name];
    else jar[name] = value;
  }
  if (JSON.stringify(jar).length > 32768) throw Error("qr_response");
}

type RequestOptions = {
  headers?: Record<string,string>; form?: Record<string,string>;
  cookies?: Record<string,string>; timeout?: number;
};

export async function request(url: string, options: RequestOptions = {}): Promise<string> {
  const dest = new URL(url);
  if (dest.protocol !== "https:" || dest.port || dest.username || dest.password ||
      !hosts.has(dest.hostname) || url.length > 8192) throw Error("qr_target");
  return send(dest,options);
}

// Keep the UC TV exchange separate from all browser, cookie and ordinary QR traffic.
export async function ucTvQuery(path:"/oauth/authorize"|"/oauth/code", query:URLSearchParams,
  headers:Record<string,string>) {
  const dest = new URL("https://open-api-drive.uc.cn"+path);
  dest.search = query.toString();
  if (path==="/oauth/authorize") return send(dest,{headers,timeout:12000});
  // A short interruption while waiting for the phone should not discard the QR.
  // Retry only this status read, never the token exchange or a provider rejection.
  try { return await send(dest,{headers,timeout:12000},undefined,true); }
  catch (error) {
    if (!(error instanceof Error) || error.message!=="qr_transient") throw error;
    return send(dest,{headers,timeout:12000},undefined,true);
  }
}
export function ucTvExchange(payload:Record<string,string>) {
  return send(new URL("https://api.extscreen.com/ucdrive/token"),{
    timeout:12000,headers:{"Accept":"application/json","User-Agent":"okhttp/4.12.0",
    "Content-Type":"application/json; charset=UTF-8"}
  },JSON.stringify(payload));
}

async function send(dest:URL,options:RequestOptions,jsonBody?:string,allowPending=false):Promise<string> {
  const headers = new Headers({ "User-Agent": UA, "Cache-Control": "no-store", ...options.headers });
  if (options.cookies) {
    const cookie = Object.entries(options.cookies).map(([k,v]) => k + "=" + v).join("; ");
    if (cookie) headers.set("Cookie", cookie);
  }
  if (options.form) headers.set("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), Math.min(35000, options.timeout ?? 10000));
  try {
    const res = await fetch(dest, {
      method: options.form || jsonBody ? "POST" : "GET", headers, redirect: "manual",
      body: options.form ? new URLSearchParams(options.form).toString() : jsonBody,
      signal: controller.signal,
    });
    if (allowPending && res.status>=500) {
      await res.body?.cancel();
      throw Error("qr_transient");
    }
    if ((!res.ok && !(allowPending && res.status===400)) || !res.body || Number(res.headers.get("Content-Length")) > maxBytes) {
      await res.body?.cancel();
      throw Error("qr_response");
    }
    if (options.cookies) updateJar(res.headers, options.cookies);
    const reader = res.body.getReader(), decoder = new TextDecoder();
    let size = 0, text = "";
    for (;;) {
      const part = await reader.read();
      if (part.done) {
        text += decoder.decode();
        // UC may signal a pending scan with a structured HTTP 400. Never accept
        // an authorization code from an unsuccessful HTTP response.
        if (!res.ok && String(JSON.parse(text)?.status) === "0") throw Error("qr_response");
        return text;
      }
      if ((size += part.value.byteLength) > maxBytes) {
        await reader.cancel();
        throw Error("qr_response");
      }
      text += decoder.decode(part.value, {stream:true});
    }
  } catch (error) {
    if (allowPending && (controller.signal.aborted || error instanceof TypeError ||
        (error instanceof Error && error.message==="qr_transient"))) throw Error("qr_transient");
    if (controller.signal.aborted) throw new DOMException("qr_timeout", "TimeoutError");
    throw Error("qr_unavailable");
  } finally {
    clearTimeout(timer);
  }
}
