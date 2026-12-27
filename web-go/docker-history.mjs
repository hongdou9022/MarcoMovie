// Export only committed build inputs. Never send a checkout through the old .dockerignore.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { localProcess, storageSelector } from './docker-harness.mjs';

export const previous = '13972d389edfdf54521ce4effa2019d2b550a772';
const root = resolve(import.meta.dirname, '..');
const git = (args, options = {}) => execFileSync('git', ['--no-replace-objects', ...args], {
  cwd:root, encoding:'utf8', stdio:'pipe', maxBuffer:32 * 1024 * 1024,
  env:{...process.env, GIT_NO_LAZY_FETCH:'1', GIT_OPTIONAL_LOCKS:'0'}, ...options
});

export function buildInput(file) {
  return /^web-go\/(?:Dockerfile(?:\.dockerignore)?|go\.(?:mod|sum)|[\w-]+\.go)$/.test(file) ||
    /^web\/(?:package(?:-lock)?\.json|admin\/(?:index\.html|src\/[\w-]+\.(?:js|css))|shared\/[\w-]+\.mjs|migrations\/\d{4}_\w+\.sql)$/.test(file);
}

function stage(tmp, role, revision) {
  const dir = join(tmp, role);
  mkdirSync(dir);
  const entries = git(['ls-tree','-rz',revision,'--','web-go','web/admin','web/shared',
    'web/migrations','web/package.json','web/package-lock.json']).split('\0').filter(Boolean)
    .map(line => line.split('\t')).filter(([,file]) => buildInput(file));
  const ids = entries.map(([meta]) => {
    assert.match(meta, /^100(?:644|755) blob [0-9a-f]{40}$/);
    return meta.split(' ')[2];
  });
  assert.ok(entries.some(([,file]) => file === 'web-go/Dockerfile'));
  if (role === 'current') git(['diff','--quiet',revision,'--',...entries.map(([,file]) => file)]);
  const blobs = git(['cat-file','--batch'], {input:ids.join('\n') + '\n', encoding:null});
  let offset = 0;
  for (const [i, [,file]] of entries.entries()) {
    const end = blobs.indexOf(10, offset);
    const [id, type, size] = blobs.toString('ascii', offset, end).split(' ');
    assert.ok(id === ids[i] && type === 'blob' && /^\d+$/.test(size));
    offset = end + 1;
    const body = blobs.subarray(offset, offset + Number(size));
    assert.equal(createHash('sha1').update('blob ' + size + '\0').update(body).digest('hex'), id);
    const path = join(dir, file);
    mkdirSync(dirname(path), {recursive:true});
    writeFileSync(path, body, {flag:'wx'});
    offset += body.length + 1;
  }
  assert.equal(offset, blobs.length);
  return {dir, revision};
}

export function sources(tmp) {
  const current = git(['rev-parse','--verify','HEAD^{commit}']).trim();
  assert.match(current, /^[0-9a-f]{40}$/);
  assert.notEqual(current, previous);
  git(['merge-base','--is-ancestor',previous,current]);
  return {old:stage(tmp,'old',previous), current:stage(tmp,'current',current)};
}

export function processPair(tmp, commits) {
  const apps = {};
  for (const [role, {dir, revision}] of Object.entries(commits)) {
    const npm = (...args) => {
      const win = process.platform === 'win32';
      execFileSync(win ? 'cmd.exe' : 'npm', win ? ['/d','/c','npm.cmd',...args] : args, {
        cwd:join(dir,'web'), stdio:'pipe',
        env:{...process.env, npm_config_ignore_scripts:'true', npm_config_offline:'true', npm_config_logs_max:'0'}
      });
    };
    npm('ci','--ignore-scripts','--offline','--no-audit','--no-fund');
    npm('run','build:admin');
    const app = apps[role] = localProcess(dir, dir, tmp);
    console.log('Go', role, revision, 'sha256:' + app.id);
  }
  assert.notEqual(apps.old.id, apps.current.id);
  return {
    select:storageSelector((role, name, fresh, input) => {
      const app = apps[role];
      if (fresh) app.create(name, input);
      else app.select(name);
      return app;
    }),
    async close() {
      await Promise.all(Object.values(apps).map(app => app.close()));
    }
  };
}
