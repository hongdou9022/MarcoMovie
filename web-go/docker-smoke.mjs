// Build a disposable Compose project, or --local for the same checks without Docker.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { setTimeout as wait } from 'node:timers/promises';
import { fingerprints, legacy, verifyUpgrade } from './docker-fixtures.mjs';
import { smoke } from './docker-harness.mjs';

const local = process.argv.includes('--local');
assert.ok(process.argv.slice(2).every(arg => arg === '--local'), 'Usage: node docker-smoke.mjs [--local]');
const get = (url, options) => fetch(url, {redirect:'error', signal:AbortSignal.timeout(10000), ...options});
const account = {username:'smoke-admin', password:randomBytes(20).toString('hex')};
const member = {username:'smoke-vip', password:randomBytes(20).toString('hex')};
const driveCredential = 'ct57-smoke-' + randomBytes(20).toString('hex');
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
  assert.ok(data.accessToken);
  assert.ok(data.deviceId);
  assert.equal(data.user.role, 'vip');
  return data;
}
async function checkChannels(adminWeb, memberWeb, upgraded = false) {
  assert.equal((await api('me', undefined, adminWeb)).role, 'admin');
  assert.equal((await api('me', undefined, memberWeb)).role, 'vip');
  assert.equal((await api('me')).role, 'vip');
  const browserToken = /(?:^|; )__Host-ct-session=([^;]+)/.exec(adminWeb.cookie)?.[1];
  assert.ok(browserToken);
  await api('me', undefined, browserToken, 401);
  await api('me', undefined, {cookie:'__Host-ct-session=' + session}, 401);
  await api('admin/recycle-bin', undefined, memberWeb, 403);
  const devices = await api('me/devices', undefined, adminWeb);
  assert.deepEqual(devices.map(d => [d.id,d.revoked]), upgraded ? [['old-tv',1]] : []);
  await api('me/drive-settings', undefined, adminWeb, 403);
  await api('me/drive-settings', undefined, session, 403);
  await api('me/drive-settings/device', undefined, memberWeb, 403);
  await api('me/media-settings', undefined, memberWeb, 403);
  await api('admin/users', undefined, session, 403);
}

async function saveDrive(web) {
  const saved = await api('me/drive-settings', {revision:0, drives:{ali:driveCredential}},
    web, 200, {method:'PATCH'});
  assert.equal(saved.drives.ali.configured, true);
  assert.ok(!JSON.stringify(saved).includes(driveCredential), 'browser response disclosed the credential');
  assert.ok((await api('me/drive-settings/device')).drives.ali === driveCredential);
}

async function published(revision) {
  for (let i = 0; i < 60; i++) {
    const state = await api('me/subscription');
    assert.equal(state.revision, revision);
    if (state.publishedRevision === revision) return;
    await wait(300);
  }
  throw Error('Publication timed out for revision ' + revision);
}

await smoke(local, async app => {
  app.create('fresh');
  origin = await app.start();
  const bootstrap = app.secret(origin);
  const entry = await (await get(origin)).text();
  assert.ok(entry.includes('CloudTV'));
  const assets = [...entry.matchAll(/(?:href|src)="(\/assets\/[^"]+)"/g)];
  assert.ok(assets.length >= 2);
  for (const [,path] of assets) assert.equal((await get(origin + path)).status, 200);
  assert.equal((await api('bootstrap/status')).initialized, false);
  await api('bootstrap', account, bootstrap, 201);
  const rejected = await api('auth/login', {...account, clientKind:'android_phone', installationId:'admin-must-not-bind'}, null, 403);
  assert.equal(rejected.error, 'vip_required');
  const adminWeb = await browserLogin(account);
  await api('admin/users', {...member, role:'vip'}, adminWeb, 201);
  const memberWeb = await browserLogin(member);
  session = (await login()).accessToken;
  await checkChannels(adminWeb, memberWeb);
  await api('me/settings/bootstrap', {fields:{gestures:false, playbackSpeed:1.5}});
  const preferences = await api('me/settings/android_phone');
  assert.equal(preferences.fields.playbackSpeed, 1.5);
  const site = {name:'Smoke',type:1,api:'https://media.example.invalid/test'};
  const primary = await api('admin/sites', {site, ordinal:1}, adminWeb);
  const alias = await api('admin/custom-lines', {site:{...site, name:'Alias'}, ordinal:2}, adminWeb);
  const archived = await api('admin/custom-lines', {site:{...site, name:'Archived'}, ordinal:23}, adminWeb);
  await api('admin/custom-lines/' + archived.id, undefined, adminWeb, 200, {method:'DELETE'});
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
  const mediaKey = randomBytes(16).toString('hex');
  const savedMetadata = await api('me/media-settings', {revision:metadata.revision, tmdb:{mode:'enabled', apiKey:mediaKey}},
    adminWeb, 200, {method:'PATCH'});
  const inherited = await request('me/media-settings/device', undefined, session, 200, {headers:{'If-None-Match':mediaTag}});
  assert.notEqual(inherited.headers.get('etag'), mediaTag, 'administrator revision must invalidate member metadata');
  assert.equal((await inherited.json()).revision, savedMetadata.revision);
  await saveDrive(memberWeb);
  const link = new URL((await api('me/subscription/rotate', {})).url);
  assert.equal(link.origin, origin);
  const pending = await api('me/subscription');
  assert.ok(pending.revision > pending.publishedRevision, 'expected queued publication before restart');

  async function persisted(revision, {upgraded = false, hasArchive = true} = {}) {
    assert.ok(bootstrap === app.secret(origin));
    assert.equal((await api('bootstrap/status')).initialized, true);
    assert.equal((await api('me')).username, member.username);
    await checkChannels(adminWeb, memberWeb, upgraded);
    assert.deepEqual(await api('me/settings/android_phone'), preferences);
    const media = await api('me/media-settings/device');
    assert.equal(media.revision, savedMetadata.revision);
    assert.ok(media.tmdb.apiKey === mediaKey);
    assert.ok((await api('me/drive-settings/device')).drives.ali === driveCredential);
    assert.equal((await api('me/drive-settings', undefined, memberWeb)).drives.ali.configured, true);
    const bin = await api('admin/recycle-bin', undefined, adminWeb);
    assert.deepEqual(bin.items.map(row => [row.id, row.ordinal]), hasArchive ? [[archived.id,23]] : []);
    await published(revision);
    const cfg = await api('me/subscription/config');
    assert.equal(cfg.sites.length, 1);
    assert.equal(cfg.sites[0].name, 'Smoke');
    assert.equal(cfg.sites[0].key, 'ct_' + primary.id);
    assert.deepEqual(cfg.sites[0].ctAlternates, ['ct_' + alias.id]);
    const shared = await get(origin + link.pathname);
    assert.equal(shared.headers.get('x-cloudtv-revision'), String(revision));
    assert.deepEqual(await shared.json(), cfg);
    const unchanged = await get(origin + link.pathname, {headers:{'If-None-Match':shared.headers.get('etag')}});
    assert.equal(unchanged.status, 304);
    const caps = await api('me/capabilities');
    assert.equal(caps.librarySync.enabled, true);
    assert.equal(caps.libraryIdentity.enabled, false);
  }

  origin = await app.start('restart');
  await persisted(pending.revision);
  const fresh = await app.backup();
  console.log('PASS', local ? 'local Go' : 'Compose', 'fresh install, restart, assets, HTTP sessions, settings, media, drive, queued publication and private link');

  for (const version of ['0013','0015']) {
    const seed = app.fixture();
    const before = legacy(seed, fresh, version);
    app.create('upgrade-' + version, app.pack(seed));
    const backup = await app.backup();
    assert.deepEqual(fingerprints(backup), fingerprints(seed));
    origin = await app.start();
    await api('me', undefined, before.adminToken, 401);
    if (version === '0013') await saveDrive(memberWeb);
    await persisted(9, {upgraded:true, hasArchive:version === '0015'});
    origin = await app.start('recreate');
    await persisted(9, {upgraded:true, hasArchive:version === '0015'});
    if (before.qr) {
      const {id, credential} = before.qr;
      const qr = 'me/drive-settings/qr/';
      assert.deepEqual(await api(qr + 'poll', {id}, memberWeb), {status:'confirmed'});
      const saved = await api(qr + 'save', {id}, memberWeb);
      assert.ok(!JSON.stringify(saved).includes(credential));
      await api(qr + 'save', {id}, memberWeb, 410);
      origin = await app.start('restart');
      assert.ok((await api('me/drive-settings/device')).drives['123'] === credential);
      await persisted(9, {upgraded:true});
      console.log('PASS simulated 123 grant across recreation, single-use save, device read after restart');
    }
    verifyUpgrade(await app.backup(), before, 9);
    console.log('PASS', version, 'upgrade, restart/recreate, migrations, original keys, administrator revocation, immutable r8 and deduplicated r9');

    // Restore to another empty project. Compare every file before the new
    // binary is allowed to touch it, then repeat the upgrade and HTTP reads.
    app.create('restore-' + version, app.pack(backup));
    assert.deepEqual(fingerprints(await app.backup()), fingerprints(seed));
    origin = await app.start();
    if (version === '0013') await saveDrive(memberWeb);
    await persisted(9, {upgraded:true, hasArchive:version === '0015'});
    if (version === '0015') {
      const restored = await api('me/drive-settings/device');
      assert.equal(restored.revision, 1);
      assert.equal('123' in restored.drives, false);
      const restore = 'admin/recycle-bin/' + archived.id + '/restore';
      await api(restore + '?removedAt=0', {}, adminWeb, 409);
      assert.equal((await api(restore, {}, adminWeb)).id, archived.id);
      origin = await app.start('restart');
      const active = await api('admin/custom-lines', undefined, adminWeb);
      assert.ok(active.some(row => row.id === archived.id && row.ordinal === 23));
      assert.deepEqual((await api('admin/recycle-bin', undefined, adminWeb)).items, []);
      console.log('PASS recycle bin stale restore rejected, original ID and ordinal restored after restart');
    }
    await login();
    await app.stop();
    console.log('PASS', version, 'cold rollback, byte comparison, repeat upgrade and login');
  }
});
