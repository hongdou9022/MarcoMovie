import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { checkCompose, checkComposeStart, localEndpoint, loopback, smokeImages } from './docker-harness.mjs';

test('allow local Docker sockets only, before contacting a daemon', () => {
  for (const host of ['unix:///var/run/docker.sock','npipe:////./pipe/docker_engine','npipe:////./pipe/dockerDesktopLinuxEngine'])
    assert.equal(localEndpoint(host), host);
  for (const host of ['ssh://remote','tcp://127.0.0.1:2375','unix://remote/socket','npipe:////remote/pipe/docker_engine',''])
    assert.throws(() => localEndpoint(host));
});

test('require one loopback port and exclude the retained site', () => {
  assert.equal(loopback('127.0.0.1:49002'), 'http://127.0.0.1:49002');
  for (const port of ['127.0.0.1:0','127.0.0.1:8787','0.0.0.0:8080','127.0.0.1:65536','localhost:8080','127.0.0.1:80/path'])
    assert.throws(() => loopback(port));
});

test('build input exceptions allow files, never entire project directories', () => {
  const rules = readFileSync(join(import.meta.dirname,'Dockerfile.dockerignore'),'utf8')
    .split(/\r?\n/).filter(line => line && !line.startsWith('#'));
  assert.equal(rules.shift(), '**');
  for (const line of rules) assert.match(line, /^!(?:web|web-go)\/(?:[\w-]+\/)*[\w*-]+\.(?:js|mjs|css|html|json|go|mod|sum|sql)$/);
});

test('offline Compose config and unsafe overrides', t => {
  const dir = mkdtempSync(join(tmpdir(),'cloudtv-compose-'));
  t.after(() => rmSync(dir,{recursive:true,force:true}));
  const empty = join(dir,'empty.env');
  writeFileSync(empty,'');
  const project = 'cloudtv-qa-config', image = project + ':smoke';
  const env = {...process.env};
  for (const k of Object.keys(env)) {
    if (/^(DOCKER_|COMPOSE_|CLOUDTV_|UC_TV_|LIBRARY_|PUBLIC_ORIGIN|BIND_ADDRESS|PORT$)/i.test(k)) delete env[k];
  }
  const args = ['--env-file',empty,'-p',project,'-f',join(import.meta.dirname,'compose.yaml'),'config','--format','json'];
  function render(extra) {
    const options = {cwd:dir, env:{...env,...extra}, encoding:'utf8'};
    let result = spawnSync('docker',['compose',...args],options);
    if (result.error?.code === 'ENOENT') result = spawnSync('docker-compose',args,options);
    if (result.error?.code === 'ENOENT') return null;
    assert.equal(result.status, 0, result.stderr);
    return JSON.parse(result.stdout);
  }
  const normal = render({});
  if (!normal) return t.skip('Compose CLI unavailable');
  assert.equal(normal.services.cloudtv.image,'cloudtv-web-go:local');
  assert.equal(normal.services.cloudtv.ports[0].published,'8080');
  const config = render({CLOUDTV_IMAGE:image, PORT:'0'});
  checkCompose(config, project, image);
  for (const change of [
    c => c.volumes.data.external = true,
    c => c.volumes.data.name = 'existing',
    c => c.services.cloudtv.volumes[0].type = 'bind',
    c => c.services.cloudtv.image = 'cloudtv-web-go:local',
    c => c.services.cloudtv.ports[0].published = '8787',
    c => c.services.cloudtv.ports[0].host_ip = '0.0.0.0',
    c => c.services.cloudtv.environment.UC_TV_SIGN_KEY = 'unexpected'
  ]) {
    const changed = structuredClone(config);
    change(changed);
    assert.throws(() => checkCompose(changed, project, image));
  }
});

test('Compose must restart the same container and replace it only on forced recreation', () => {
  const state = (Id, StartedAt, Running = true) => ({Id, State:{StartedAt, Running}});
  const first = state('one', 't1'), next = state('one', 't2'), replaced = state('two', 't2');
  checkComposeStart(first, next, 'restart');
  checkComposeStart(first, replaced, 'recreate');
  assert.throws(() => checkComposeStart(first, first, 'restart'));
  assert.throws(() => checkComposeStart(first, replaced, 'restart'));
  assert.throws(() => checkComposeStart(first, next, 'recreate'));
  assert.throws(() => checkComposeStart(first, state('one', 't2', false), 'restart'));
});

function imageFixture() {
  const tags = new Map();
  const images = smokeImages((cmd, action, ...args) => {
    assert.equal(cmd, 'image');
    const tag = args.at(-1).replace(/^reference=/, '');
    if (action === 'ls') {
      assert.ok(args.includes('-aq') && args.includes('--no-trunc'));
      return tags.get(tag)?.Id || '';
    }
    if (action === 'inspect') return JSON.stringify([tags.get(tag)]);
    assert.equal(action, 'rm');
    assert.deepEqual(args, ['--no-prune',tag]);
    assert.ok(tags.delete(tag));
  });
  function build(tag, fail = false) {
    return images.build(tag, 'owner', 'run', () => {
      tags.set(tag,{Id:'sha256:' + (tags.size + 1).toString().repeat(64), Config:{Labels:{owner:'run'}}});
      if (fail) throw Error('CLI failed after export');
    });
  }
  return {tags, images, build};
}

test('Compose cleanup covers failures after exporting either tag', () => {
  for (const tag of ['test:smoke','test:ui']) {
    const {images, tags, build} = imageFixture();
    if (tag === 'test:ui') assert.equal(build('test:smoke'), images.verify('test:smoke'));
    assert.throws(() => build(tag,true), /CLI failed after export/);
    assert.ok(tags.has(tag));
    images.close();
    assert.equal(tags.size, 0);
  }
});

test('Compose cleanup leaves unrelated tags and changed images alone', () => {
  for (const change of [info => info.Id = 'sha256:' + 'f'.repeat(64), info => info.Config.Labels = {}]) {
    const {images, tags, build} = imageFixture();
    tags.set('existing:smoke',{Id:'sha256:' + 'a'.repeat(64)});
    assert.throws(() => build('existing:smoke'), /already in use/);
    build('test:smoke');
    build('test:ui');
    change(tags.get('test:smoke'));
    assert.throws(() => images.verify('test:smoke'));
    assert.throws(() => images.close(), /cleanup failed/);
    assert.deepEqual([...tags.keys()], ['existing:smoke','test:smoke']);
  }
});
