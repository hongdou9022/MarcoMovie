// One cookie jar per origin. Tab coordination and recent display names share
// one record. All credentials and account selectors stay in HttpOnly cookies.
export function browserSession({ storage = localStorage, locks = navigator.locks,
  send = fetch, marker = () => crypto.randomUUID(), onSignedOut = () => {},
  observe = globalThis.addEventListener?.bind(globalThis) } = {}) {
  const key = "cloudtv:web-session:v1";
  let identity;
  const read = () => {
    let state;
    try { state = JSON.parse(storage.getItem(key) || "null"); }
    catch { return null; }
    if (!state?.identity || !state.csrf) return null;
    if (!Array.isArray(state.recent) || state.recent.length > 5 ||
        !state.recent.every(r => typeof r?.id === "string" && r.id && typeof r.username === "string" && r.username))
      delete state.recent;
    return state;
  };
  const write = (record) => record ? storage.setItem(key, JSON.stringify(record)) : storage.removeItem(key);
  function remember(state, user) {
    if (!user?.id || !user?.username) return state;
    const {id, username} = user;
    const recent = (state.recent || []).filter(entry => entry.id !== id && entry.username !== username);
    return {...state, recent: [{id, username}, ...recent.slice(0, 4)]};
  }
  function activate(data, recent) {
    const next = marker();
    try {
      write(remember({identity: next, csrf: data.csrf, recent}, data.user));
      identity = next;
    } catch (error) {
      // Set-Cookie may already have committed the new account.
      try { write(null); } finally { signedOut(); }
      throw error;
    }
  }
  function signedOut() {
    identity = undefined;
    onSignedOut();
  }
  observe?.("storage", (event) => {
    if ((event.key === key || event.key === null) && identity && read()?.identity !== identity)
      signedOut();
  });
  observe?.("pageshow", () => {
    if (identity && read()?.identity !== identity) signedOut();
  });
  const lock = (mode, work) => {
    if (!locks) throw Error("当前浏览器不支持安全的多标签会话，请用新版浏览器打开 CloudTV。");
    return locks.request(key, { mode }, work);
  };
  const call = async (path, method, body, state) => {
    const owner = state?.recent?.[0]?.id;
    const res = await send("/api/v2/" + path, {
      method, credentials: "same-origin",
      headers: {
        ...(owner ? {"X-CloudTV-Account": owner} : {}),
        ...(method === "GET" ? {} : {
          "Content-Type": "application/json",
          "X-CSRF-Token": state?.csrf || "",
        }),
      },
      ...(body !== undefined ? {body: JSON.stringify(body)} : {}),
    });
    const data = await res.json();
    if (res.status === 409 && data.error === "account_changed" && state?.identity === identity) {
      signedOut();
    }
    return { ok: res.ok, status: res.status, data };
  };
  const checked = ({ok, status, data}) => {
    if (!ok) throw Error((data.error || status) + " · " + (data.requestId || ""));
    return data;
  };
  function current(expected) {
    const state = read();
    if (!state || state.identity !== expected || expected !== identity) {
      if (identity && (!state || state.identity !== identity)) signedOut();
      throw Error("会话已在其他页面更改，请刷新后重新操作。");
    }
    return state;
  }
  async function rotate(state, nextIdentity) {
    const result = await call("auth/refresh", "POST", {}, state);
    if (result.status === 401) { write(null); if (identity) signedOut(); }
    const {csrf} = checked(result);
    const next = {identity: nextIdentity, csrf, recent: state?.recent};
    write(next);
    return next;
  }
  return {
    recent: () => current(identity).recent?.slice(1) || [],
    startup: () => lock("exclusive", async () => {
      const state = read();
      if (state) {
        identity = state.identity;
        const result = await call("me", "GET", undefined, state);
        if (result.status !== 401) {
          const user = checked(result);
          if (!state.recent?.length && user.id) write(remember(state, user));
          return user;
        }
      }
      const next = await rotate(state, state?.identity || marker());
      identity = next.identity;
      const user = checked(await call("me", "GET", undefined, next));
      write(remember(next, user));
      return user;
    }),
    async request(path, method = "GET", body) {
      if (path === "bootstrap/status" && method === "GET") return checked(await call(path, method, body));
      if (path === "auth/login") return lock("exclusive", async () => {
        const data = checked(await call(path, method, body));
        activate(data);
        return data;
      });
      const expected = identity;
      const invalidate = path === "auth/logout" || path === "me/password";
      const switching = path === "auth/switch";
      // A slow read must not block a change of identity. Guard its request
      // with the account ID on the server and its response with the tab marker.
      const attempt = method === "GET" ? async () => {
        const {pending, state} = await lock("shared", () => {
          const state = current(expected);
          return {pending: call(path, method, body, state), state};
        });
        const result = await pending;
        current(expected);
        return {result, state};
      } : () => lock(invalidate || switching ? "exclusive" : "shared", async () => {
        const state = current(expected);
        let result;
        try {
          result = await call(path, method, body, state);
        } catch (error) {
          if (switching) {
            // A lost response can still have changed the cookie jar. Never
            // replay this POST. Keep the old workspace only if /me confirms it.
            const probe = await call("me", "GET", undefined, state).catch(() => null);
            if (read()?.identity === expected && (!probe?.ok || probe.data.id !== state.recent?.[0]?.id)) {
              try { write(null); } finally { if (identity === expected) signedOut(); }
            }
          }
          throw error;
        }
        current(expected);
        if (switching && result.ok) activate(result.data, state.recent);
        if (invalidate && result.ok) {
          write(null);
          identity = undefined;
        }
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
