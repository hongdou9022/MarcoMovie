import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { checkCompose, localEndpoint, loopback } from './docker-harness.mjs';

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
