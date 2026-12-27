// Historical server -> current -> historical restore -> current. No SQL seeds.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { setTimeout as wait } from 'node:timers/promises';
import { checkAssets, get, smokeClient } from './docker-client.mjs';
import { checkHistory, fingerprints } from './docker-fixtures.mjs';
import { unpack, waitHealthy } from './docker-harness.mjs';
import { sources, processPair } from './docker-history.mjs';

const secret = () => randomBytes(20).toString('hex');
const admin = {username:'rollback-admin', password:secret()};
const member = {username:'rollback-member', password:secret()};
const phone = {...member, clientKind:'android_phone', installationId:'rollback-phone'};
const tv = {...admin, clientKind:'android_tv', installationId:'rollback-tv'};
const metadata = secret(), drive = secret();
const state = {};
const {api, browserLogin} = smokeClient(state);
let phase = 'arguments';

async function seed(bootstrap) {
  assert.equal((await api('bootstrap/status')).initialized, false);
  await api('bootstrap', admin, bootstrap, 201);
  const web = await browserLogin(admin);
  await api('admin/users', {...member, role:'vip'}, web, 201);
  const legacy = await api('auth/login', tv, null);
  state.session = (await api('auth/login', phone, null)).accessToken;
  await api('me/settings/bootstrap', {fields:{gestures:false, playbackSpeed:1.5}});
  const settings = await api('me/settings/android_phone');
  assert.equal(settings.fields.playbackSpeed, 1.5);
  await api('me/media-settings', {revision:0, tmdb:{mode:'enabled', apiKey:metadata}}, web, 200, {method:'PATCH'});
  const site = {name:'Original', type:1, api:'https://media.example.invalid/test'};
  const primary = await api('admin/sites', {site, ordinal:1}, web);
  const alias = await api('admin/custom-lines', {site:{...site, name:'Alias'}, ordinal:2}, web);
  const link = new URL((await api('me/subscription/rotate', {})).url);
  assert.ok(link.origin === state.origin && /^\/s\/[a-f0-9]{64}\/tvbox\.json$/.test(link.pathname));
  const {revision, published} = await api('me/subscription/generate', {});
  assert.ok(revision > 0 && published === revision);
  const config = await api('me/subscription/config');
  assert.deepEqual(config.sites.map(s => s.key), ['ct_' + primary.id, 'ct_' + alias.id]);
  return {web, bootstrap, settings, revision, config, path:link.pathname,
    device:legacy.deviceId, adminToken:legacy.accessToken};
}

async function readBack(before, upgraded, writeDrive, signal) {
  // Check pre-upgrade sessions as well as fresh logins at each destination.
  assert.equal((await api('me', undefined, before.web)).role, 'admin');
  assert.equal((await api('me')).username, member.username);
  const web = await browserLogin(admin);
  assert.equal((await api('me', undefined, web)).role, 'admin');
  const login = await api('auth/login', phone, null);
  assert.deepEqual(await api('me/settings/android_phone', undefined, login.accessToken), before.settings);
  const expected = before.revision + Number(upgraded);
  if (upgraded) {
    await api('me', undefined, before.adminToken, 401);
    await api('auth/login', tv, null, 403);
    if (writeDrive) {
      const memberWeb = await browserLogin(member);
      assert.equal((await api('me/drive-settings', undefined, memberWeb)).revision, 0);
      await api('me/drive-settings', {revision:0, drives:{ali:drive}}, memberWeb, 200, {method:'PATCH'});
    }
    assert.ok((await api('me/drive-settings/device')).drives.ali === drive);
  } else {
    assert.equal((await api('me', undefined, before.adminToken)).deviceId, before.device);
  }
  const media = await api('me/media-settings/device', undefined, upgraded ? state.session : before.adminToken);
  assert.ok(media.tmdb.apiKey === metadata);
  for (let i = 0; ; i++) {
    const sub = await api('me/subscription');
    assert.equal(sub.revision, expected);
    if (sub.publishedRevision === expected) break;
    assert.ok(i < 60);
    await wait(250, undefined, {signal});
  }
  const config = await api('me/subscription/config');
  if (upgraded) {
    const [first, second] = before.config.sites;
    assert.deepEqual(config.sites, [{...first, ctAlternates:[second.key]}]);
  } else assert.deepEqual(config, before.config);
  const shared = await get(state.origin + before.path);
  assert.equal(shared.headers.get('x-cloudtv-revision'), String(expected));
  assert.deepEqual(await shared.json(), config);
}

export async function exercise(tmp, pair, signal) {
  let app, before;
  state.session = undefined;
  function copy() {
    const bytes = app.backup();
    const dir = mkdtempSync(join(tmp,'snapshot-'));
    unpack(dir, bytes);
    return {bytes, dir, hashes:fingerprints(dir)};
  }
  async function boot(role, name, {fresh = false, restore, restart = false} = {}) {
    signal?.throwIfAborted();
    phase = name + ' / ' + role + (restart ? ' restart' : ' create');
    app = pair.select(role, name, fresh, restore?.bytes);
    if (restore) assert.deepEqual(copy().hashes, restore.hashes);
    phase = name + ' / ' + role + ' health';
    state.origin = await app.start(signal);
    await waitHealthy(state.origin, signal);
    signal?.throwIfAborted();
    app.command('healthcheck', state.origin);
    await checkAssets(state.origin);
    const bootstrap = app.command('bootstrap-secret', state.origin);
    if (!before) {
      phase = 'historical HTTP writes';
      before = await seed(bootstrap);
    }
    assert.ok(bootstrap === before.bootstrap);
    phase = name + ' / ' + role + ' HTTP reads';
    await readBack(before, role === 'current', !restart, signal);
    signal?.throwIfAborted();
    phase = name + ' / ' + role + ' cold backup';
    await app.stop();
    return copy();
  }
  const backup = await boot('old', 'seed', {fresh:true});
  const original = checkHistory(backup.dir, before, false);
  console.log('PASS historical writes, login, settings, encrypted metadata, two lines, 13 migrations, four keys, snapshots:', original.snapshots.length);

  async function upgrade(name, restore) {
    const first = await boot('current', name, {fresh:!!restore, restore});
    const migrated = checkHistory(first.dir, before, true, original);
    const restarted = await boot('current', name, {restart:true});
    checkHistory(restarted.dir, before, true, migrated);
    return restarted.hashes;
  }
  const retained = await upgrade('upgrade', backup);
  console.log('PASS separate upgrade, 17 migrations, five keys, admin revocation, one new revision, restart');
  const rollback = await boot('old', 'restore', {fresh:true, restore:backup});
  checkHistory(rollback.dir, before, false, original);
  console.log('PASS cold restore into empty storage, historical login and data before re-upgrade');
  await upgrade('restore');
  phase = 'preserved storage';
  app = pair.select('current','upgrade');
  assert.deepEqual(copy().hashes, retained);
  app = pair.select('old','seed');
  assert.deepEqual(copy().hashes, backup.hashes);
  console.log('PASS repeat upgrade and restart, original and first upgraded stores unchanged');
}

// A separate offline builder may stage its own verified runtime contexts in tmp.
// The CLI accepts no external files, Docker names, endpoints or build commands.
export async function runRollback({local = false, prepare = sources} = {}) {
  const tmp = mkdtempSync(join(tmpdir(), 'cloudtv-rollback-'));
  const abort = new AbortController();
  const interrupt = () => abort.abort();
  process.on('SIGINT', interrupt);
  process.on('SIGTERM', interrupt);
  let pair;
  try {
    phase = 'committed build inputs';
    const commits = prepare(tmp);
    if (local) {
      phase = 'offline npm and Go builds';
      pair = processPair(tmp, commits);
    } else {
      phase = 'local Docker CLI and Linux engine';
      const {dockerPair} = await import('./docker-engine.mjs');
      pair = dockerPair(tmp);
      phase = 'BuildKit images';
      pair.build(commits);
    }
    await exercise(tmp, pair, abort.signal);
    abort.signal.throwIfAborted();
  } catch (err) {
    // Do not emit command stderr, URLs, cookies, response bodies or bootstrap output.
    const line = /docker-[\w-]+\.mjs:\d+/.exec(err.stack)?.[0] || '';
    console.error('FAIL', abort.signal.aborted ? 'interrupted' : phase, line);
    process.exitCode = 1;
  } finally {
    try { await pair?.close(); }
    catch { console.error('FAIL disposable resource cleanup'); process.exitCode = 1; }
    finally {
      process.off('SIGINT', interrupt);
      process.off('SIGTERM', interrupt);
      rmSync(tmp, {recursive:true, force:true, maxRetries:5});
    }
  }
  if (!process.exitCode) console.log('PASS', local ? 'historical Go processes (no containers)' : 'Docker images and volumes', 'and cleanup');
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  const args = process.argv.slice(2);
  const local = args.length === 1 && args[0] === '--local';
  assert.ok(!args.length || local, 'Usage: node docker-rollback.mjs [--local]');
  await runRollback({local});
}
