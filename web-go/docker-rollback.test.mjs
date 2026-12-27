// Control-flow tests only. A passing run does not establish an image rollback.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import { dockerPair } from './docker-engine.mjs';
import { checkSnapshots } from './docker-fixtures.mjs';
import { checkRuntime, storageSelector } from './docker-harness.mjs';
import { buildInput, previous, sources } from './docker-history.mjs';

function scratch(t) {
  const dir = mkdtempSync(join(tmpdir(), 'ct65-test-'));
  t.after(() => rmSync(dir, {recursive:true, force:true, maxRetries:5}));
  return dir;
}

test('two distinct committed source trees, excluding local data even with the old ignore file', t => {
  const {old, current} = sources(scratch(t));
  assert.equal(old.revision, previous);
  assert.notEqual(current.revision, previous);
  for (const [src,n] of [[old,13],[current,17]]) {
    assert.equal(readdirSync(join(src.dir,'web/migrations')).length, n);
    for (const file of readdirSync(src.dir,{recursive:true, withFileTypes:true})) {
      assert.ok(file.isDirectory() || file.isFile());
    }
  }
  for (const path of ['web/.env','web/admin/.env','web-go/data/secrets.json','web-go/data/test.go',
    'web-go/test.sqlite-wal','web-go/docker-smoke.mjs','web/../key','web/shared/local.json'])
    assert.ok(!buildInput(path));
});

test('no existing store as a restore target and no downgrade in place', () => {
  const select = storageSelector(() => {});
  const bytes = Buffer.from('sample');
  select('old','seed',true);
  select('current','upgrade',true,bytes);
  select('current','upgrade');
  select('old','restore',true,bytes);
  select('current','restore');
  for (const args of [['old','upgrade'],['old','restore'],['current','seed'],['old','restore',true,bytes],
    ['current','upgrade',false,bytes],['old','../data',true],['old','existing']])
    assert.throws(() => select(...args));
});

test('keep all earlier snapshots if the old background publisher woke between writes', t => {
  const db = new DatabaseSync(':memory:');
  t.after(() => db.close());
  db.exec('CREATE TABLE snapshots(target_id,revision,object_key,etag,created_at);' +
    'CREATE TABLE catalog_chunks(object_key,part,parts,body)');
  const before = {revision:2, config:{sites:['one','two']}};
  function add(n, value) {
    const body = JSON.stringify(value);
    const etag = createHash('sha256').update(body).digest('hex');
    db.prepare("INSERT INTO snapshots VALUES('default',?,?,?,?)").run(n,n,etag,n);
    db.prepare('INSERT INTO catalog_chunks VALUES(?,0,1,?)').run(n,body);
  }
  add(1,{sites:['one']});
  add(2,before.config);
  const old = checkSnapshots(db,before,false);
  assert.equal(old.length, 2);
  assert.throws(() => checkSnapshots(db,before,true,old));
  add(3,{sites:['merged']});
  const upgraded = checkSnapshots(db,before,true,old);
  assert.deepEqual(checkSnapshots(db,before,true,upgraded), upgraded);
  db.exec("UPDATE catalog_chunks SET body='changed' WHERE object_key=1");
  assert.throws(() => checkSnapshots(db,before,true,upgraded));
  db.exec('DELETE FROM snapshots WHERE revision=1');
  assert.throws(() => checkSnapshots(db,before,true,old));
});

const runtime = (image, volume) => ({
  Image:image, Config:{User:'65532:65532', Entrypoint:['/cloudtv'], Healthcheck:{Test:['CMD','/cloudtv','healthcheck']}},
  HostConfig:{ReadonlyRootfs:true, Privileged:false, CapDrop:['ALL'], SecurityOpt:['no-new-privileges=true']},
  Mounts:[{Type:'volume', Name:volume, Destination:'/data', RW:true}],
  NetworkSettings:{Ports:{'8080/tcp':[{HostIp:'127.0.0.1', HostPort:'49190'}]}}
});

test('runtime must have the pinned image, expected data mount, restricted identity and single local port', () => {
  const check = c => checkRuntime(c,'expected','test');
  assert.equal(check(runtime('expected','test')), 'http://127.0.0.1:49190');
  for (const change of [
    c => c.Image = 'other', c => c.Config.User = 'root', c => c.Config.Healthcheck.Test = ['NONE'],
    c => c.HostConfig.ReadonlyRootfs = false, c => c.HostConfig.Privileged = true,
    c => c.HostConfig.SecurityOpt = [], c => c.HostConfig.CapAdd = ['SYS_ADMIN'],
    c => c.Mounts[0].Name = 'other', c => c.Mounts[0].Type = 'bind',
    c => c.NetworkSettings.Ports['8080/tcp'][0].HostIp = '0.0.0.0',
    c => c.NetworkSettings.Ports['8080/tcp'][0].HostPort = '8787'
  ]) {
    const info = runtime('expected','test');
    change(info);
    assert.throws(() => check(info));
  }
});

// Emulate CLI responses, including partial creation and failing health checks.
function fake(t, fault) {
  t.mock.method(console,'log',() => {});
  const tmp = scratch(t), calls = [];
  const items = {container:new Map(), volume:new Map(), image:new Map()};
  const ids = () => (calls.length + 1).toString(16).padStart(64,'0');
  const build = {old:{dir:tmp, revision:previous}, current:{dir:tmp, revision:'1'.repeat(40)}};
  function cli(args) {
    const [cmd, sub] = args, last = args.at(-1);
    const value = flag => args[args.indexOf(flag) + 1];
    const labels = Object.fromEntries(args.flatMap((a,i) => a === '--label' ? [args[i+1].split('=')] : []));
    calls.push(args);
    if (cmd === 'info') return 'linux';
    if (sub === 'ls') {
      assert.match(value('--filter'), /^label=io\.cloudtv\.ct65\.run=[0-9a-f]{32}$/);
      // Docker 29 + containerd can hide untagged images from the default list.
      if (cmd === 'image' && !args.includes('-a')) return '';
      return [...items[cmd].keys()].join('\n');
    }
    if (sub === 'inspect') return JSON.stringify([items[cmd].get(last)]);
    if (sub === 'rm') {
      assert.ok(items[cmd].delete(last));
      return last;
    }
    if (cmd === 'build') {
      assert.equal(value('--builder'), 'default');
      assert.ok(!args.includes('-t') && !args.includes('--tag'));
      const id = 'sha256:' + ids();
      const config = runtime().Config;
      items.image.set(id,{Id:id, Os:'linux', Config:{...config, Labels:labels}});
      if (fault === 'partial') throw Error('partial build');
      const key = items.image.size === 1 ? 'containerimage.config.digest' : 'containerimage.digest';
      writeFileSync(value('--metadata-file'), JSON.stringify({[key]:fault === 'wrong-id' ? 'bad' : id}));
      return '';
    }
    if (cmd === 'volume' && sub === 'create') {
      const id = ids();
      items.volume.set(id,{Name:id, Driver:'local', Labels:labels});
      return id;
    }
    if (cmd === 'create') {
      assert.ok(items.image.has(last) && args.includes('--pull=never'));
      assert.equal(value('--publish'),'127.0.0.1::8080');
      const volume = /src=([0-9a-f]{64}),/.exec(value('--mount'))[1];
      assert.ok(items.volume.has(volume));
      const id = ids(), c = runtime(last,volume);
      c.Config.Labels = labels;
      items.container.set(id,{...c, Id:id, State:{Status:'created'}});
      return id;
    }
    if (cmd === 'run') {
      assert.ok(args.includes('--network=none') && args.includes('--read-only'));
      assert.ok(items.image.has(args.at(-3)));
      return Buffer.from('data');
    }
    if (cmd === 'start' || cmd === 'stop') {
      items.container.get(last).State = cmd === 'start'
        ? {Running:true, Health:{Status:fault === 'health' ? 'unhealthy' : 'healthy'}}
        : {Running:false, Status:'exited', ExitCode:0};
      return last;
    }
    throw Error('unexpected command');
  }
  return {pair:dockerPair(tmp,cli), calls, items, build};
}

test('control flow uses the same container ID for stop/start and never backs up live storage', async t => {
  const {pair, calls, build} = fake(t);
  pair.build(build);
  const app = pair.select('current','upgrade',true,Buffer.from('data'));
  await app.start();
  assert.throws(() => app.backup());
  assert.throws(() => pair.select('old','seed',true));
  app.stop();
  assert.ok(app.backup().length);
  const restarted = pair.select('current','upgrade');
  await restarted.start();
  restarted.stop();
  const starts = calls.filter(a => a[0] === 'start');
  assert.equal(starts.length, 2);
  assert.deepEqual(starts[0], starts[1]);
  assert.equal(calls.filter(a => a[0] === 'create').length,1);
  pair.close();
  const lists = calls.filter(([kind, sub]) => kind === 'image' && sub === 'ls');
  assert.ok(lists.length >= 6 && lists.every(args => args.includes('-a')));
});

for (const fault of ['partial','wrong-id','health','abort']) {
  test('cleanup after ' + fault, async t => {
    const {pair, items, build} = fake(t, fault);
    if (fault === 'partial' || fault === 'wrong-id') assert.throws(() => pair.build(build));
    else {
      pair.build(build);
      const app = pair.select('old','seed',true);
      await assert.rejects(app.start(fault === 'abort' ? AbortSignal.abort() : undefined));
    }
    pair.close();
    assert.deepEqual(Object.values(items).map(m => m.size), [0,0,0]);
  });
}

test('cleanup refuses changed ownership or newly tagged images, still attempts independent cleanup', t => {
  const {pair, items, build} = fake(t);
  pair.build(build);
  pair.select('old','seed',true);
  for (const volume of items.volume.values()) volume.Labels = {};
  items.image.values().next().value.RepoTags = ['retained:other'];
  assert.throws(() => pair.close());
  assert.deepEqual(Object.values(items).map(m => m.size), [0,1,1]);
});
