import assert from 'node:assert/strict';

export const get = (url, options) => fetch(url, {redirect:'error', signal:AbortSignal.timeout(10000), ...options});

export async function checkAssets(origin) {
  const entry = await (await get(origin)).text();
  assert.ok(entry.includes('CloudTV'));
  const assets = [...entry.matchAll(/(?:href|src)="(\/assets\/[^"]+)"/g)];
  assert.ok(assets.length >= 2);
  for (const [,path] of assets) assert.equal((await get(origin + path)).status, 200);
}

export function smokeClient(state) {
  async function request(path, body, auth = state.session, status = 200, options = {}) {
    const {origin} = state;
    const headers = {'Content-Type':'application/json', ...options.headers};
    if (typeof auth === 'string') headers.Authorization = 'Bearer ' + auth;
    else if (auth) {
      // Fetch has no cookie jar. Replay only this isolated test's browser cookies;
      // never convert them to a native bearer token for successful API calls.
      headers.Cookie = auth.cookie;
      headers.Origin = origin;
      headers['X-CSRF-Token'] = auth.csrf;
    }
    const r = await get(origin + '/api/v2/' + path, {
      method:options.method || (body === undefined ? 'GET' : 'POST'),
      headers, body:JSON.stringify(body)
    });
    assert.equal(r.status, status, path);
    return r;
  }
  async function api(...args) {
    return (await request(...args)).json();
  }
  async function browserLogin(credentials) {
    const response = await request('auth/login', credentials, null, 200, {headers:{Origin:state.origin}});
    const data = await response.json(), cookies = response.headers.getSetCookie();
    assert.equal('accessToken' in data, false, 'browser login must not return a bearer');
    assert.equal('refreshToken' in data, false, 'browser login must not return a refresh bearer');
    assert.equal(data.deviceId, null);
    assert.ok(data.csrf);
    assert.equal(cookies.length, 2);
    for (const cookie of cookies) {
      assert.match(cookie, /; Secure(?:;|$)/i);
      assert.match(cookie, /; HttpOnly(?:;|$)/i);
      assert.match(cookie, /; SameSite=Strict(?:;|$)/i);
    }
    return {cookie:cookies.map(cookie => cookie.split(';')[0]).join('; '), csrf:data.csrf};
  }
  return {request, api, browserLogin};
}
