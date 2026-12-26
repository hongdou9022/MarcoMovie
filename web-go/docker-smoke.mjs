// Use a disposable Compose project, or --local for the same checks without Docker.
import { execFileSync, spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import assert from 'node:assert/strict';
import { setTimeout as wait } from 'node:timers/promises';

const project = 'cloudtvgo-qa-' + randomBytes(10).toString('hex');
const compose = resolve(import.meta.dirname, 'compose.yaml');
const local = process.argv.includes('--local');
let dir, program, child, env;
async function stopLocal() {
  if (child && child.exitCode === null && child.signalCode === null) {
    const exited = once(child, 'exit');
    child.kill();
    await exited;
  }
}
async function startLocal() {
  if (!dir) {
    dir = mkdtempSync(join(tmpdir(), 'cloudtv-go-smoke-'));
    program = join(dir, process.platform === 'win32' ? 'smoke.exe' : 'smoke');
    execFileSync('go', ['build','-o',program,'.'], {cwd:import.meta.dirname,stdio:'inherit'});
    env = {...process.env, DATA_DIR:dir, LISTEN_ADDR:'127.0.0.1:0', PUBLIC_ORIGIN:'',
      ADMIN_DIR:resolve(import.meta.dirname,'../web/dist/admin'), MIGRATIONS_DIR:resolve(import.meta.dirname,'../web/migrations'),
      LIBRARY_SYNC_ENABLED:'1', LIBRARY_IDENTITY_ENABLED:'0', LIBRARY_IDENTITY_ACCOUNTS:''};
    for (const key of ['BOOTSTRAP_SECRET','LIBRARY_PAGE_SECRET','CATALOG_KEY','METADATA_KEY','DRIVE_KEY','UC_TV_CLIENT_ID','UC_TV_SIGN_KEY']) delete env[key];
  }
  await stopLocal();
  child = spawn(program, [], {cwd:dir,env,stdio:['ignore','ignore','pipe']});
  const output = createInterface({input:child.stderr});
  for await (const line of output) {
    const listening = line.match(/CloudTV listening on (127\.0\.0\.1:\d+)$/);
    if (listening) return 'http://' + listening[1];
    console.error(line);
  }
  throw Error('Local smoke server failed to start');
}
function docker(...args) {
  return execFileSync('docker', ['compose', '-p', project, '-f', compose, ...args], {
    encoding: 'utf8',
    env: {...process.env, BIND_ADDRESS:'127.0.0.1', PORT:'0', PUBLIC_ORIGIN:'',
      LIBRARY_SYNC_ENABLED:'1', LIBRARY_IDENTITY_ENABLED:'0', LIBRARY_IDENTITY_ACCOUNTS:''}
  }).trim();
}
const secret = () => local ? execFileSync(program,['bootstrap-secret'],{cwd:dir,env,encoding:'utf8'}).trim()
  : docker('exec', '-T', 'cloudtv', '/cloudtv', 'bootstrap-secret');
const address = () => 'http://' + docker('port', 'cloudtv', '8080');
const account = {username:'smoke-admin', password:randomBytes(20).toString('hex')};
const member = {username:'smoke-vip', password:randomBytes(20).toString('hex')};
const driveCredential = 'ct45-smoke-' + randomBytes(20).toString('hex');
let origin, session;
async function request(path, body, auth = session, status = 200, options = {}) {
  const headers = {'Content-Type':'application/json', ...options.headers};
  if (typeof auth === 'string') headers.Authorization = 'Bearer ' + auth;
  else if (auth) {
    // Fetch has no cookie jar. Replay only this isolated test's browser cookies;
    // never convert them to a native bearer token for successful API calls.
    headers.Cookie = auth.cookie;
    headers.Origin = origin;
    headers['X-CSRF-Token'] = auth.csrf;
  }
  const r = await fetch(origin + '/api/v2/' + path, {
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
  const response = await request('auth/login', credentials, null, 200, {headers:{Origin:origin}});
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
async function login() {
  const data = await api('auth/login', {...member, clientKind:'android_phone', installationId:'phone-test'}, null);
  session = data.accessToken;
  assert.ok(session);
  assert.ok(data.deviceId);
  assert.equal(data.user.role, 'vip');
  return data;
}
async function checkChannels(adminWeb, memberWeb) {
  assert.equal((await api('me', undefined, adminWeb)).role, 'admin');
  assert.equal((await api('me', undefined, memberWeb)).role, 'vip');
  assert.equal((await api('me')).role, 'vip');
  const browserToken = /(?:^|; )__Host-ct-session=([^;]+)/.exec(adminWeb.cookie)?.[1];
  assert.ok(browserToken);
  await api('me', undefined, browserToken, 401);
  await api('me', undefined, {cookie:'__Host-ct-session=' + session}, 401);
  assert.deepEqual(await api('me/devices', undefined, adminWeb), []);
  await api('me/drive-settings', undefined, adminWeb, 403);
  await api('me/drive-settings', undefined, session, 403);
  await api('me/drive-settings/device', undefined, memberWeb, 403);
  await api('me/media-settings', undefined, memberWeb, 403);
  await api('admin/users', undefined, session, 403);
}

try {
  if (!local) docker('up', '--no-build', '-d', '--wait', '--wait-timeout', '40');
  origin = local ? await startLocal() : address();
  const bootstrap = secret();
  const entry = await (await fetch(origin)).text();
  assert.ok(entry.includes('CloudTV'));
  const assets = [...entry.matchAll(/(?:href|src)="(\/assets\/[^"]+)"/g)];
  assert.ok(assets.length >= 2);
  for (const [,path] of assets) assert.equal((await fetch(origin + path)).status, 200);
  assert.equal((await api('bootstrap/status')).initialized, false);
  await api('bootstrap', account, bootstrap, 201);
  const rejected = await api('auth/login', {...account, clientKind:'android_phone', installationId:'admin-must-not-bind'}, null, 403);
  assert.equal(rejected.error, 'vip_required');
  const adminWeb = await browserLogin(account);
  await api('admin/users', {...member, role:'vip'}, adminWeb, 201);
  const memberWeb = await browserLogin(member);
  await login();
  await checkChannels(adminWeb, memberWeb);
  await api('admin/sites', {site:{name:'Smoke',type:1,api:'https://media.example.invalid/test'}}, adminWeb);
  const media = await request('me/media-settings/device');
  const mediaTag = media.headers.get('etag');
  assert.match(mediaTag, /^"media-3-[a-f0-9]{64}"$/);
  assert.equal((await media.json()).tmdb.mode, 'disabled');
  const staleTag = mediaTag.replace('media-3-', 'media-2-');
  const stale = await request('me/media-settings/device', undefined, session, 200, {headers:{'If-None-Match':staleTag}});
  assert.equal(stale.headers.get('etag'), mediaTag, 'old media-2 cache must receive a full media-3 response');
  assert.equal((await stale.json()).tmdb.mode, 'disabled');
  await request('me/media-settings/device', undefined, session, 304, {headers:{'If-None-Match':mediaTag}});
  const metadata = await api('me/media-settings', undefined, adminWeb);
  const savedMetadata = await api('me/media-settings', {revision:metadata.revision, tmdb:{mode:'disabled', apiKey:null}},
    adminWeb, 200, {method:'PATCH'});
  const inherited = await request('me/media-settings/device', undefined, session, 200, {headers:{'If-None-Match':mediaTag}});
  assert.notEqual(inherited.headers.get('etag'), mediaTag, 'administrator revision must invalidate member metadata');
  assert.equal((await inherited.json()).revision, savedMetadata.revision);
  const drives = await api('me/drive-settings', undefined, memberWeb);
  const savedDrives = await api('me/drive-settings', {revision:drives.revision, drives:{ali:driveCredential}},
    memberWeb, 200, {method:'PATCH'});
  assert.equal(savedDrives.drives.ali.configured, true);
  assert.ok(!JSON.stringify(savedDrives).includes(driveCredential), 'browser response must not disclose the credential');
  const deviceDrives = await api('me/drive-settings/device');
  assert.equal(deviceDrives.drives.ali, driveCredential);
  const link = new URL((await api('me/subscription/rotate', {})).url);
  assert.equal(link.origin, origin);
  if (!local) docker('restart', 'cloudtv');
  origin = local ? await startLocal() : address();
  for (let i=0; i<40; i++) {
    try { if ((await fetch(origin + '/health')).ok) break; } catch {}
    await wait(250);
  }
  assert.ok(bootstrap === secret());
  assert.equal((await api('bootstrap/status')).initialized, true);
  assert.equal((await api('me')).username, member.username);
  await checkChannels(adminWeb, memberWeb);
  const restoredDrives = await api('me/drive-settings/device');
  assert.deepEqual(restoredDrives, deviceDrives, 'saved DRIVE_KEY must still decrypt the member credential after restart');
  assert.equal((await api('me/drive-settings', undefined, memberWeb)).drives.ali.configured, true);
  assert.equal((await api('me/media-settings/device')).revision, savedMetadata.revision);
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
  console.log('PASS', local ? 'local Go' : 'Compose', 'restart, assets, admin web-only, VIP sessions, channel separation, DRIVE_KEY, media-3 ETag, publication, private link and library gates');
} finally {
  if (local) {
    await stopLocal();
    if (dir) rmSync(dir,{recursive:true,force:true,maxRetries:5});
  } else docker('down', '--volumes');
}
