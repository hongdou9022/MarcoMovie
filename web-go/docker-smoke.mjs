// Run only against an isolated, disposable Compose project.
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { resolve } from 'node:path';
import assert from 'node:assert/strict';
import { setTimeout as wait } from 'node:timers/promises';

const project = 'cloudtvgo-qa-' + randomBytes(10).toString('hex');
const compose = resolve(import.meta.dirname, 'compose.yaml');
function docker(...args) {
  return execFileSync('docker', ['compose', '-p', project, '-f', compose, ...args], {
    encoding: 'utf8',
    env: {...process.env, BIND_ADDRESS:'127.0.0.1', PORT:'0', PUBLIC_ORIGIN:'',
      LIBRARY_SYNC_ENABLED:'1', LIBRARY_IDENTITY_ENABLED:'0', LIBRARY_IDENTITY_ACCOUNTS:''}
  }).trim();
}
const secret = () => docker('exec', '-T', 'cloudtv', '/cloudtv', 'bootstrap-secret');
const address = () => 'http://' + docker('port', 'cloudtv', '8080');
const account = {username:'smoke', password:randomBytes(20).toString('hex')};
let origin, session;
async function api(path, body, token = session, status = 200) {
  const headers = {'Content-Type':'application/json'};
  if (token) headers.Authorization = 'Bearer ' + token;
  const r = await fetch(origin + '/api/v2/' + path, {
    method:body ? 'POST' : 'GET', headers, body:JSON.stringify(body)
  });
  assert.equal(r.status, status, path);
  return r.json();
}
async function login() {
  const data = await api('auth/login', {...account, clientKind:'android_phone', installationId:'phone-test'});
  session = data.accessToken;
  assert.ok(session);
}

try {
  docker('up', '--no-build', '-d', '--wait', '--wait-timeout', '40');
  origin = address();
  const bootstrap = secret();
  const entry = await (await fetch(origin)).text();
  assert.ok(entry.includes('CloudTV'));
  const assets = [...entry.matchAll(/(?:href|src)="(\/assets\/[^"]+)"/g)];
  assert.ok(assets.length >= 2);
  for (const [,path] of assets) assert.equal((await fetch(origin + path)).status, 200);
  assert.equal((await api('bootstrap/status')).initialized, false);
  await api('bootstrap', account, bootstrap, 201);
  await login();
  await api('admin/sites', {site:{name:'Smoke',type:1,api:'https://media.example.invalid/test'}});
  const link = new URL((await api('me/subscription/rotate', {})).url);
  assert.equal(link.origin, origin);
  docker('restart', 'cloudtv');
  origin = address();
  for (let i=0; i<40; i++) {
    try { if ((await fetch(origin + '/health')).ok) break; } catch {}
    await wait(250);
  }
  assert.ok(bootstrap === secret());
  assert.equal((await api('bootstrap/status')).initialized, true);
  assert.equal((await api('me')).username, account.username);
  await login();
  for (let i=0; i<50; i++) {
    if ((await api('me/subscription')).publishedRevision > 0) break;
    await wait(300);
  }
  const cfg = await api('me/subscription/config');
  assert.equal(cfg.sites[0].name, 'Smoke');
  const shared = await fetch(origin + link.pathname);
  assert.deepEqual(await shared.json(), cfg);
  const unchanged = await fetch(origin + link.pathname, {headers:{'If-None-Match':shared.headers.get('etag')}});
  assert.equal(unchanged.status, 304);
  const caps = await api('me/capabilities');
  assert.equal(caps.librarySync.enabled, true);
  assert.equal(caps.libraryIdentity.enabled, false);
  console.log('PASS Compose restart, assets, account, keys, session, pending publication, private link, ETag, library gates');
} finally {
  docker('down', '--volumes');
}
