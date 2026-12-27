// Only disposable projects. No caller-supplied volume, image, URL or data directory.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { setTimeout as wait } from 'node:timers/promises';

const here = import.meta.dirname;
const root = resolve(here, '..');
export const flags = {PUBLIC_ORIGIN:'', LIBRARY_SYNC_ENABLED:'1', LIBRARY_IDENTITY_ENABLED:'0',
  LIBRARY_IDENTITY_ACCOUNTS:'', UC_TV_CLIENT_ID:'', UC_TV_SIGN_KEY:''};
export const archive = {maxBuffer:32 * 1024 * 1024};
const pack = dir => execFileSync('tar', ['-C', dir, '-cf', '-', '.'], archive);
export const unpack = (dir, input) => execFileSync('tar', ['-C', dir, '-xf', '-'], {...archive, input});

export function localEndpoint(host) {
  if (!/^unix:\/\/\/[^/]\S*$/.test(host) &&
      !/^npipe:\/\/\/\/\.\/pipe\/(?:docker_engine|dockerDesktopLinuxEngine)$/i.test(host)) {
    throw Error('Smoke tests require a local Docker socket or named pipe');
  }
  return host;
}

export function loopback(address) {
  assert.ok(process.env.NODE_USE_ENV_PROXY !== '1' && !process.execArgv.includes('--use-env-proxy') &&
    !process.env.NODE_OPTIONS?.includes('--use-env-proxy'), 'Disable Node environment proxy for loopback smoke tests');
  const port = Number(/^127\.0\.0\.1:(\d+)$/.exec(address)?.[1]);
  assert.ok(port > 0 && port <= 65535 && port !== 8787, 'Unexpected smoke endpoint');
  return 'http://127.0.0.1:' + port;
}

export function checkCompose(config, project, image) {
  assert.equal(config.name, project);
  assert.deepEqual(Object.keys(config.services), ['cloudtv']);
  assert.deepEqual(Object.keys(config.volumes), ['data']);
  const service = config.services.cloudtv;
  assert.equal(service.read_only, true);
  assert.deepEqual(service.cap_drop, ['ALL']);
  assert.ok(service.security_opt.includes('no-new-privileges:true'));
  assert.equal(service.image, image);
  assert.equal(resolve(service.build.context), root);
  assert.equal(service.build.dockerfile.replaceAll('\\','/'), 'web-go/Dockerfile');
  assert.equal(config.volumes.data.name, project + '_data');
  assert.ok(!config.volumes.data.external && !config.volumes.data.driver_opts);
  assert.ok(!config.volumes.data.driver || config.volumes.data.driver === 'local');
  assert.equal(service.volumes.length, 1);
  const [mount] = service.volumes;
  assert.ok(mount.type === 'volume' && mount.source === 'data' && mount.target === '/data');
  assert.equal(service.ports.length, 1);
  const [port] = service.ports;
  assert.ok(port.host_ip === '127.0.0.1' && port.published === '0' && port.target === 8080);
  assert.deepEqual(Object.keys(service.environment).sort(), Object.keys(flags).sort());
  for (const [key, value] of Object.entries(flags)) assert.ok(service.environment[key] === value, key);
}

// The original must stay old. Once either copy is upgraded it cannot be
// selected by the old reader, even if the test sequence is edited later.
export function storageSelector(select) {
  const versions = new Map();
  return (role, name, fresh = false, input) => {
    assert.ok(role === 'old' || role === 'current');
    assert.ok(['seed','upgrade','restore'].includes(name));
    assert.equal(fresh, !versions.has(name));
    assert.equal(!!input, fresh && name !== 'seed');
    if (name === 'seed' || (fresh && name === 'restore')) assert.equal(role, 'old');
    if (name === 'upgrade' || versions.get(name) === 'current') assert.equal(role, 'current');
    const result = select(role, name, fresh, input);
    versions.set(name, role);
    return result;
  };
}

export function localProcess(tmp, source = root, dataRoot = tmp) {
  const program = join(tmp, process.platform === 'win32' ? 'smoke.exe' : 'smoke');
  const env = {...process.env, ...flags, GOWORK:'off', GOFLAGS:'', LISTEN_ADDR:'127.0.0.1:0',
    ADMIN_DIR:join(source,'web/dist/admin'), MIGRATIONS_DIR:join(source,'web/migrations')};
  for (const key of Object.keys(env)) {
    if (/^(BOOTSTRAP_SECRET|LIBRARY_PAGE_SECRET|CATALOG_KEY|METADATA_KEY|DRIVE_KEY)$/i.test(key)) delete env[key];
  }
  execFileSync('go', ['build','-trimpath','-buildvcs=false','-o', program,'.'], {cwd:join(source,'web-go'), stdio:'pipe', env});
  const digest = () => createHash('sha256').update(readFileSync(program)).digest('hex');
  const id = digest();
  function select(name) { env.DATA_DIR = join(dataRoot, name); }
  let child;
  async function stop() {
    if (child && child.exitCode === null && child.signalCode === null) {
      const exited = once(child, 'exit');
      child.kill();
      await exited;
    }
  }
  return {
    id, select,
    create(name, input) {
      select(name);
      mkdirSync(env.DATA_DIR);
      if (input) unpack(env.DATA_DIR, input);
    },
    async start() {
      await stop();
      assert.equal(digest(), id, 'Local executable changed');
      child = spawn(program, [], {cwd:tmp, env, stdio:['ignore','ignore','pipe']});
      const timeout = setTimeout(() => child.kill(), 30000);
      try {
        for await (const line of createInterface({input:child.stderr})) {
          const listening = line.match(/CloudTV listening on (\S+)$/);
          if (listening) return loopback(listening[1]);
        }
        throw Error('Local smoke server failed to start');
      } finally {
        clearTimeout(timeout);
      }
    },
    command(action, origin) {
      return execFileSync(program, [action], {cwd:tmp, encoding:'utf8',
        env:{...env, LISTEN_ADDR:new URL(origin).host}}).trim();
    },
    stop, backup: () => pack(env.DATA_DIR), close:stop
  };
}

export function localDocker() {
  // Inspect only local CLI metadata, then pin the endpoint for every daemon call.
  let host = process.env.DOCKER_HOST;
  if (!host) {
    try {
      host = execFileSync('docker', ['context','inspect','--format','{{.Endpoints.docker.Host}}'],
        {encoding:'utf8', stdio:'pipe'}).trim();
    } catch (err) {
      if (err.code !== 'ENOENT') throw err;
      throw Error('Docker CLI unavailable. Install a local Linux engine or use --local for process checks.');
    }
  }
  localEndpoint(host);
  const env = {...process.env};
  for (const k of Object.keys(env)) {
    if (/^(DOCKER_|COMPOSE_|BUILDX_|BUILDKIT_)/i.test(k)) delete env[k];
  }
  return {...env, DOCKER_HOST:host};
}

export function checkRuntime(info, image, volume) {
  const {Config:c, HostConfig:h, Mounts:mounts} = info;
  assert.equal(info.Image, image);
  assert.equal(c.User, '65532:65532');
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

// Remember the intended tag before starting the CLI. BuildKit can finish
// exporting an image even when the CLI later reports an error.
export function smokeImages(run) {
  const claimed = new Map();
  const lookup = tag => run('image','ls','-aq','--no-trunc','--filter','reference=' + tag);
  function verify(tag, optional = false) {
    const claim = claimed.get(tag);
    assert.ok(claim);
    const id = lookup(tag);
    if (!id && optional) return;
    assert.match(id, /^sha256:[a-f0-9]{64}$/);
    if (claim.id) assert.equal(id, claim.id, 'Smoke image changed');
    const [info] = JSON.parse(run('image','inspect',tag));
    assert.ok(info.Id === id && info.Config.Labels?.[claim.label] === claim.owner,
      'Unrecognized smoke image ownership');
    return id;
  }
  return {
    build(tag, label, owner, build) {
      assert.ok(!claimed.has(tag) && !lookup(tag), 'Smoke tag already in use');
      const claim = {label, owner};
      claimed.set(tag, claim);
      build();
      claim.id = verify(tag);
      return claim.id;
    },
    verify,
    close() {
      const errors = [];
      for (const tag of claimed.keys()) {
        try {
          if (verify(tag, true)) run('image','rm','--no-prune',tag);
          assert.equal(lookup(tag), '', 'Smoke tag still present');
        } catch (err) { errors.push(err); }
      }
      if (errors.length) throw new AggregateError(errors, 'Smoke image cleanup failed');
    }
  };
}

export function checkComposeStart(previous, next, mode) {
  assert.equal(next.Id !== previous.Id, mode === 'recreate', 'Unexpected Compose container replacement');
  assert.ok(next.State.Running && next.State.StartedAt && next.State.StartedAt !== previous.State.StartedAt,
    'Compose did not start the container');
}

function composeProject(tmp) {
  const prefix = 'cloudtv-qa-' + randomBytes(10).toString('hex');
  const image = prefix + ':smoke', helper = prefix + ':ui';
  const projectLabel = 'com.docker.compose.project', helperLabel = 'io.cloudtv.smoke.run';
  const env = localDocker();
  Object.assign(env, flags, {COMPOSE_BAKE:'false', CLOUDTV_IMAGE:image,
    DOCKER_CONFIG:join(tmp,'docker-config'), BIND_ADDRESS:'127.0.0.1', PORT:'0'});
  mkdirSync(env.DOCKER_CONFIG);
  const empty = join(tmp, 'empty.env');
  writeFileSync(empty, '');
  const docker = (args, options = {}) => execFileSync('docker', args, {cwd:tmp, env, stdio:'pipe', ...options});
  const run = (...args) => docker(args, {encoding:'utf8', maxBuffer:8 * 1024 * 1024}).trim();
  assert.equal(run('info', '--format', '{{.OSType}}'), 'linux', 'Linux containers required');
  console.log('Compose scope', prefix);
  let project, volume, container, imageId, helperId;
  const compose = (...args) => run('compose','--env-file',empty,'-p',project,'-f',join(here,'compose.yaml'),...args);
  const images = smokeImages(run);
  const volumeExists = name => run('volume','ls','-q','--filter','name=^' + name + '$') === name;
  function checkVolume() {
    const [v] = JSON.parse(run('volume','inspect',volume));
    assert.ok(v.Name === volume && v.Labels?.[projectLabel] === project &&
      v.Driver === 'local' && !Object.keys(v.Options || {}).length, 'Unexpected smoke volume');
  }
  function inspect() {
    const id = compose('ps','-aq','cloudtv');
    assert.match(id, /^[a-f0-9]{64}$/);
    const [info] = JSON.parse(run('container','inspect',id));
    assert.ok(info.Id === id && info.Image === imageId && info.Config.Labels?.[projectLabel] === project);
    assert.equal(info.Mounts.length, 1);
    assert.equal(info.Mounts[0].Name, volume);
    return info;
  }
  function down() {
    if (!volume) return;
    compose('down');
    if (volumeExists(volume)) {
      checkVolume();
      run('volume','rm',volume);
    }
    assert.ok(!volumeExists(volume));
    volume = container = null;
  }
  // The production image is scratch. Use tar from its UI build stage, offline
  // and as the application UID, only while the application is stopped.
  function transfer(input) {
    checkVolume();
    const mount = 'type=volume,source=' + volume + ',target=/data,volume-nocopy' + (input ? '' : ',readonly');
    const args = ['run','--rm','-i','--pull=never','--network=none','--read-only','--user','65532:65532',
      '--cap-drop=ALL','--security-opt=no-new-privileges=true','--mount',mount,'--entrypoint','sh',helperId,'-ec'];
    const checks = 'test "$(stat -c %u:%g:%a /data)" = 65532:65532:700; ';
    return docker([...args, checks + (input ? 'entries=$(ls -A /data); test -z "$entries"; umask 077; tar -C /data --no-same-permissions -xf -'
      : 'test "$(stat -c %u:%g:%a /data/secrets.json)" = 65532:65532:600; tar -C /data -cf - .')], {...archive, input});
  }
  return {
    create(name, input) {
      down();
      project = prefix + '-' + name;
      const config = JSON.parse(compose('config','--format','json'));
      checkCompose(config, project, image);
      if (!imageId) {
        imageId = images.build(image, projectLabel, project, () => compose('build','--builder','default','cloudtv'));
        helperId = images.build(helper, helperLabel, prefix, () =>
          run('build','--builder','default','--label',helperLabel + '=' + prefix,'--target','ui','-t',helper,'-f',join(here,'Dockerfile'),root));
        console.log('Compose images', imageId, helperId);
      }
      images.verify(image);
      assert.ok(!volumeExists(config.volumes.data.name));
      volume = config.volumes.data.name;
      compose('create','--no-build','--pull','never','cloudtv');
      checkVolume();
      container = inspect();
      assert.equal(container.State.Status, 'created');
      if (input) transfer(input);
    },
    start(mode) {
      images.verify(image);
      if (mode === 'restart') compose('restart','cloudtv');
      else compose('up','--no-build','--pull','never','-d','--wait','--wait-timeout','60',
        ...(mode === 'recreate' ? ['--force-recreate'] : []), 'cloudtv');
      const next = inspect();
      checkComposeStart(container, next, mode);
      container = next;
      return checkRuntime(next, imageId, volume);
    },
    command: action => run('exec',container.Id,'/cloudtv',action),
    stop() {
      compose('stop','cloudtv');
      const info = inspect();
      assert.equal(info.Id, container.Id);
      assert.ok(!info.State.Running && !info.State.OOMKilled && info.State.ExitCode === 0);
      container = info;
    },
    backup: () => transfer(),
    close() {
      try { down(); }
      finally { images.close(); }
    }
  };
}

export async function waitHealthy(origin, signal) {
  for (let i = 0; i < 40; i++) {
    let ready = false;
    try {
      const health = await fetch(origin + '/health', {redirect:'error', signal:AbortSignal.timeout(1000)});
      ready = health.ok && (await health.json()).service === 'cloudtv';
    } catch {}
    if (ready) return;
    await wait(250, undefined, {signal});
  }
  throw Error('CloudTV did not become healthy');
}

export async function smoke(local, test) {
  const tmp = mkdtempSync(join(tmpdir(), 'cloudtv-go-smoke-'));
  let app;
  try {
    app = local ? localProcess(tmp) : composeProject(tmp);
    await test({
      create: app.create, stop: app.stop,
      async start(mode) {
        const origin = await app.start(mode);
        await waitHealthy(origin);
        app.command('healthcheck', origin);
        return origin;
      },
      secret: origin => app.command('bootstrap-secret', origin),
      async backup() {
        await app.stop();
        const dir = mkdtempSync(join(tmp, 'backup-'));
        unpack(dir, app.backup());
        return dir;
      },
      fixture: () => mkdtempSync(join(tmp, 'fixture-')),
      pack
    });
  } finally {
    try { await app?.close(); }
    finally { rmSync(tmp, {recursive:true, force:true, maxRetries:5}); }
  }
}
