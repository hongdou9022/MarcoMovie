// Cross-image drill. No Compose project, supplied names, image tags or host mounts.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { archive, flags, localDocker, loopback, storageSelector } from './docker-harness.mjs';

const owner = 'io.cloudtv.ct65.run';
const revisionKey = 'org.opencontainers.image.revision';
const roleKey = 'io.cloudtv.ct65.role';
const digest = /^sha256:[a-f0-9]{64}$/;
const objectId = /^[a-f0-9]{64}$/;
const uid = '65532:65532';
const restricted = ['--pull=never','--read-only','--user',uid,'--cap-drop=ALL',
  '--security-opt=no-new-privileges=true','--log-driver=none'];

function client(tmp) {
  const env = {...localDocker(), DOCKER_BUILDKIT:'1', BUILDX_GIT_INFO:'false',
    DOCKER_CONFIG:join(tmp,'docker-config')};
  mkdirSync(env.DOCKER_CONFIG);
  return (args, input) => execFileSync('docker', args, {
    cwd:tmp, env, stdio:'pipe', timeout:args[0] === 'build' ? 1200000 : 60000, ...archive, input
  });
}

export function checkRuntime(info, image, volume) {
  const {Config:c, HostConfig:h, Mounts:mounts} = info;
  assert.equal(info.Image, image);
  assert.equal(c.User, uid);
  assert.deepEqual(c.Entrypoint, ['/cloudtv']);
  assert.deepEqual(c.Healthcheck.Test, ['CMD','/cloudtv','healthcheck']);
  assert.ok(h.ReadonlyRootfs && !h.Privileged && !h.CapAdd?.length);
  assert.deepEqual(h.CapDrop, ['ALL']);
  assert.ok(h.SecurityOpt.some(opt => /^no-new-privileges(?:[:=]true)?$/.test(opt)));
  assert.equal(mounts.length, 1);
  const [m] = mounts;
  assert.ok(m.Type === 'volume' && m.Name === volume && m.Destination === '/data' && m.RW);
  const bindings = info.NetworkSettings.Ports;
  assert.deepEqual(Object.keys(bindings), ['8080/tcp']);
  const ports = bindings['8080/tcp'];
  assert.equal(ports.length, 1);
  return loopback(ports[0].HostIp + ':' + ports[0].HostPort);
}

export function dockerPair(tmp, docker = client(tmp)) {
  const run = (...args) => docker(args).toString().trim();
  const token = randomBytes(16).toString('hex'), label = owner + '=' + token;
  const images = {}, volumes = new Map();
  const kinds = ['container','volume','image'];
  function list(kind) {
    // The containerd image store can hide untagged BuildKit outputs without -a.
    const options = kind === 'volume' ? [] : ['--no-trunc','-a'];
    const result = run(kind,'ls','-q',...options,'--filter','label=' + label);
    return [...new Set(result.split(/\r?\n/).filter(Boolean))];
  }
  function inspect(kind, id) {
    assert.match(id, kind === 'image' ? digest : objectId);
    const [info] = JSON.parse(run(kind,'inspect',id));
    const isVolume = kind === 'volume';
    assert.equal(isVolume ? info.Name : info.Id, id);
    assert.ok((isVolume ? info.Labels : info.Config.Labels)?.[owner] === token);
    if (isVolume) assert.ok(info.Driver === 'local' && !Object.keys(info.Options || {}).length);
    return info;
  }
  assert.equal(run('info','--format','{{.OSType}}'), 'linux');
  for (const kind of kinds) assert.equal(list(kind).length, 0);
  console.log('Docker scope', label);

  function build(role, {revision, dir}) {
    const file = join(tmp,role + '.json');
    run('build','--builder','default','--load','--provenance=false','--metadata-file',file,
      '--label',label,'--label',roleKey + '=' + role,'--label',revisionKey + '=' + revision,
      ...(role === 'helper' ? ['--target','ui'] : []), '-f',join(dir,'web-go/Dockerfile'),dir);
    // The classic image store uses a config digest, containerd can use the manifest.
    const meta = JSON.parse(readFileSync(file, 'utf8'));
    const matches = list('image').filter(id =>
      [meta['containerimage.config.digest'],meta['containerimage.digest']].includes(id));
    assert.equal(matches.length, 1);
    const [id] = matches;
    const {Config:c, Os:os} = inspect('image', id);
    assert.ok(c.Labels[revisionKey] === revision && c.Labels[roleKey] === role && os === 'linux');
    if (role !== 'helper') {
      assert.equal(c.User, uid);
      assert.deepEqual(c.Entrypoint, ['/cloudtv']);
      assert.deepEqual(c.Healthcheck.Test, ['CMD','/cloudtv','healthcheck']);
    }
    assert.ok(!Object.values(images).includes(id));
    images[role] = id;
    console.log('Docker', role, revision, id);
  }

  function transfer(volume, operation, input, legacy = false) {
    inspect('volume',volume);
    const checks = 'test "$(stat -c %u:%g:%a /data)" = 65532:65532:700; ';
    const populated = 'test "$(stat -c %u:%g:%a /data/secrets.json)" = 65532:65532:600; ' +
      'test "$(stat -c %u:%g /data/cloudtv.sqlite)" = 65532:65532';
    // Historical COPY may have created a 0755 mount point. Only the owner of
    // a verified empty, newly allocated legacy volume may tighten it.
    const empty = 'test "$(stat -c %u:%g /data)" = 65532:65532; entries=$(ls -A /data); test -z "$entries"; ' +
      (legacy ? 'if test "$(stat -c %a /data)" = 755; then chmod 700 /data; fi; ' : '') + checks;
    const script = {
      empty,
      restore:empty + 'umask 000; tar -C /data -xf -; ' + checks + populated,
      backup:checks + populated + '; tar -C /data -cf - .'
    }[operation];
    const mount = 'type=volume,src=' + volume + ',dst=/data,volume-nocopy' + (operation === 'backup' ? ',readonly' : '');
    return docker(['run','--rm','-i','--label',label,...restricted,'--network=none','--mount',mount,
      '--entrypoint','sh',images.helper,'-ec',script], input);
  }

  const containers = new Map();
  let active;
  function select(role, name, fresh, input) {
    assert.ok(!active);
    const image = images[role];
    assert.match(image, digest);
    if (fresh) {
      const volume = run('volume','create','--driver','local','--label',label);
      assert.ok(![...volumes.values()].includes(volume));
      volumes.set(name, volume);
    }
    const volume = volumes.get(name);
    inspect('volume',volume);
    const existing = containers.get(volume);
    if (existing?.image === image) return existing.app;
    // Create without starting so Docker initializes /data from the scratch image.
    const id = run('create','--label',label,...restricted,'--health-interval=2s',
      '--publish','127.0.0.1::8080','--mount','type=volume,src=' + volume + ',dst=/data',
      ...Object.entries(flags).flatMap(([k,v]) => ['--env',k + '=' + v]), image);
    const info = inspect('container', id);
    assert.ok(info.Image === image && info.State.Status === 'created');
    if (fresh) transfer(volume, input ? 'restore' : 'empty', input, role === 'old');
    const app = {
      async start(signal) {
        signal?.throwIfAborted();
        assert.ok(!active && containers.get(volume).app === app);
        const prior = inspect('container', id);
        assert.ok(prior.Image === image && ['created','exited'].includes(prior.State.Status));
        active = id;
        run('start',id);
        for (let i = 0; i < 60; i++) {
          const c = inspect('container', id);
          assert.ok(c.State.Running && c.State.Health.Status !== 'unhealthy');
          if (c.State.Health.Status === 'healthy') return checkRuntime(c, image, volume);
          await wait(500, undefined, {signal});
        }
        throw Error('Health timeout');
      },
      command(action) {
        assert.equal(active, id);
        return run('exec',id,'/cloudtv',action);
      },
      stop() {
        assert.equal(active, id);
        run('stop','--time','30',id);
        const {State:s} = inspect('container',id);
        assert.ok(!s.Running && s.Status === 'exited' && s.ExitCode === 0 && !s.OOMKilled);
        active = undefined;
      },
      backup() {
        assert.ok(!active);
        return transfer(volume, 'backup');
      }
    };
    containers.set(volume, {image, app});
    return app;
  }

  return {
    build({old, current, helper = current}) {
      build('old',old);
      build('current',current);
      build('helper',helper);
    },
    select:storageSelector(select),
    close() {
      // Include partial creations, even if the CLI never returned their IDs.
      let failed = false;
      for (const kind of kinds) {
        let ids;
        try { ids = list(kind); } catch { failed = true; continue; }
        for (const id of ids) {
          try {
            const info = inspect(kind,id);
            if (kind === 'image') assert.ok(!info.RepoTags?.length);
            const options = kind === 'container' ? ['--force'] : kind === 'image' ? ['--no-prune'] : [];
            run(kind,'rm',...options,id);
          } catch { failed = true; }
        }
      }
      for (const kind of kinds) assert.equal(list(kind).length, 0);
      assert.ok(!failed);
    }
  };
}
