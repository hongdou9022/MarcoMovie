// One cookie jar per origin. Only the non-bearer CSRF nonce and a random
// login identity marker are shared; access/refresh cookies stay HttpOnly.
export function browserSession({ storage = localStorage, locks = navigator.locks,
  send = fetch, marker = () => crypto.randomUUID(), onSignedOut = () => {},
  observe = globalThis.addEventListener?.bind(globalThis) } = {}) {
  const key = "cloudtv:web-session:v1";
  let identity;
  const read = () => JSON.parse(storage.getItem(key) || "null");
  const write = (record) => record ? storage.setItem(key, JSON.stringify(record)) : storage.removeItem(key);
  function signedOut() {
    identity = undefined;
    onSignedOut();
  }
  observe?.("storage", (event) => {
    if ((event.key === key || event.key === null) && identity && read()?.identity !== identity)
      signedOut();
  });
  const lock = (mode, work) => {
    if (!locks) throw Error("当前浏览器不支持安全的多标签会话，请用新版浏览器打开 CloudTV。");
    return locks.request(key, { mode }, work);
  };
  const call = async (path, method, body, state) => {
    const res = await send("/api/v2/" + path, {
      method, credentials: "same-origin",
      headers: method === "GET" ? {} : {
        "Content-Type": "application/json",
        "X-CSRF-Token": state?.csrf || "",
      },
      ...(body !== undefined ? {body: JSON.stringify(body)} : {}),
    });
    return { ok: res.ok, status: res.status, data: await res.json() };
  };
  const checked = ({ok, status, data}) => {
    if (!ok) throw Error((data.error || status) + " · " + (data.requestId || ""));
    return data;
  };
  function current(expected) {
    const state = read();
    if (!state || state.identity !== expected || expected !== identity) {
      if (!state || state.identity !== identity) signedOut();
      throw Error("会话已在其他页面更改，请刷新后重新操作。");
    }
    return state;
  }
  async function rotate(state, nextIdentity) {
    const result = await call("auth/refresh", "POST", {}, state);
    if (result.status === 401) { write(null); if (identity) signedOut(); }
    const {csrf} = checked(result);
    const next = {identity: nextIdentity, csrf};
    write(next);
    return next;
  }
  return {
    startup: () => lock("exclusive", async () => {
      const state = read();
      if (state) {
        identity = state.identity;
        const result = await call("me", "GET", undefined, state);
        if (result.status !== 401) return checked(result);
      }
      const next = await rotate(state, state?.identity || marker());
      identity = next.identity;
      return checked(await call("me", "GET", undefined, next));
    }),
    async request(path, method = "GET", body) {
      if (path === "bootstrap/status" && method === "GET") return checked(await call(path, method, body));
      if (path === "auth/login") return lock("exclusive", async () => {
        const data = checked(await call(path, method, body));
        identity = marker();
        write({identity, csrf: data.csrf});
        return data;
      });
      const expected = identity;
      const invalidate = path === "auth/logout" || path === "me/password";
      const attempt = () => lock(invalidate ? "exclusive" : "shared", async () => {
        const state = current(expected);
        const result = await call(path, method, body, state);
        if (invalidate && result.ok) write(null);
        return {result, state};
      });
      const first = await attempt();
      if (first.result.status !== 401) return checked(first.result);
      await lock("exclusive", async () => {
        const state = current(expected);
        if (state.csrf !== first.state.csrf) return;
        // A different renderer may have released the lock after updating the
        // shared cookies, before its localStorage change is visible here.
        const probe = await call("me", "GET", undefined, state);
        const latest = current(expected);
        if (probe.status !== 401) checked(probe);
        else if (latest.csrf === state.csrf) await rotate(latest, expected);
      });
      return checked((await attempt()).result);
    },
  };
}
