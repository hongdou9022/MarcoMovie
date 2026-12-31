// Run the existing Worker HTTP assertions against the Go test binary.
// No real D1, R2, Queue or external feed is used.
import { registerHooks } from 'node:module';
import { spawn, spawnSync } from 'node:child_process';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { createInterface } from 'node:readline';
import { DatabaseSync } from 'node:sqlite';
import { randomUUID } from 'node:crypto';
import { cpSync, mkdtempSync, rmSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { tmpdir } from 'node:os';
import { pathToFileURL } from 'node:url';

const here = import.meta.dirname, web = resolve(here, '../web');
let goResponses = 0;
// Opt-in Android checks also use native host-test inputs or archived JVM fixtures.
const androidSuites = ['android-library-wire', 'library-source-crosswire', 'library-date-crosswire'];
const suites = ['account-switch.integration', 'updates.integration', 'tv-login.integration', 'lan-push.integration', 'managed-media.integration', 'recycle-bin.integration',
  'library.integration', 'library-identity.integration', 'library-identity-boundaries',
  'library-identity-rollout', 'library-races', 'worker.integration'];

function database(db) {
  return {
    async exec(sql) { db.exec(sql); },
    async batch(statements) {
      db.exec('BEGIN IMMEDIATE');
      try {
        const results = await Promise.all(statements.map(stmt=>stmt.run()));
        db.exec('COMMIT');
        return results;
      } catch (error) {
        db.exec('ROLLBACK');
        throw error;
      }
    },
    prepare(sql) {
      const stmt = db.prepare(sql);
      let args = [];
      return {
        bind(...values) { args = values; return this; },
        async first(key) {
          const row = stmt.get(...args);
          if (!row) return null;
          return key ? row[key] : {...row};
        },
        async all() { return {results: stmt.all(...args).map(row => ({...row}))}; },
        async run() { return {meta:stmt.run(...args)}; }
      };
    }
  };
}

export class Miniflare {
  constructor(options) {
    this.options = options;
    this.ready = this.start();
  }
  async start() {
    const dir = this.options.d1Persist || process.cwd();
    const file = join(dir, this.options.d1Persist ? 'persistent.db' : randomUUID()+'.db');
    this.sqlite = new DatabaseSync(file);
    this.databases = new Map([['DB', this.sqlite]]);
    this.sqlite.exec('PRAGMA busy_timeout=10000; PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON');
    this.upstream = createServer(async (req,res) => {
      try {
        const chunks=[];
        for await (const chunk of req) chunks.push(chunk);
        const fixture = await this.options.outboundService(new Request(req.headers['x-fixture-url'], {
          method:req.method, headers:req.headers,
          ...(['GET','HEAD'].includes(req.method)?{}:{body:Buffer.concat(chunks)})
        }));
        const headers=Object.fromEntries(fixture.headers);
        if (fixture.headers.has('set-cookie')) headers['set-cookie']=fixture.headers.getSetCookie();
        res.writeHead(fixture.status, headers);
        res.end(Buffer.from(await fixture.arrayBuffer()));
      } catch (e) {
        console.error(e.message);
        res.writeHead(502).end();
      }
    });
    this.upstream.listen(0,'127.0.0.1');
    await once(this.upstream,'listening');
    this.proc = spawn(process.env.GO_TEST_BINARY,['-test.run=^TestWebFixture$'],{
      env:{...process.env,CLOUDTV_GO_FIXTURE:'1'},stdio:['pipe','pipe','inherit']
    });
    this.proc.stdin.write(JSON.stringify({
      DB:file, Bindings:{...this.options.bindings, ADMIN_DIR:join(web,'dist/admin')},
      Upstream:'http://127.0.0.1:'+this.upstream.address().port, Queue:!!this.options.queueConsumers
    })+'\n');
    const output = createInterface({input:this.proc.stdout});
    const [line] = await once(output,'line');
    if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(line)) throw Error('Go fixture did not return its loopback URL');
    return new URL(line);
  }
  async getD1Database(name='DB') {
    await this.ready;
    if (!this.options.d1Databases.includes(name)) throw Error('Unknown fixture database '+name);
    // The two upgrade histories in the TV suite must start from independent empty databases.
    if (!this.databases.has(name)) {
      const db=new DatabaseSync(':memory:');
      db.exec('PRAGMA foreign_keys=ON');
      this.databases.set(name,db);
    }
    return database(this.databases.get(name));
  }
  async dispatchFetch(input, init) {
    const u = new URL(input);
    // The Go receipt lookup and apply are serialized in one transaction.
    // Stage the competing commit before that transaction starts.
    if (u.pathname.endsWith('/library/sync')) await this.options.serviceBindings?.AFTER_RECEIPT_READ?.();
    // Preserve the test URL independently of the Origin supplied by the caller.
    const headers=new Headers(init?.headers);
    headers.set('X-Fixture-Origin',u.origin);
    const response=await fetch(new URL(u.pathname+u.search,await this.ready), {...init,headers});
    if (response.headers.get('x-cloudtv-fixture')!=='go') throw Error('Integration response did not come from Go');
    goResponses++;
    return response;
  }
  async dispose() {
    const closed=once(this.proc,'close');
    this.proc.stdin.end();
    await closed;
    for (const db of this.databases.values()) db.close();
    this.upstream.close();
  }
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href===import.meta.url) {
  const temp = mkdtempSync(join(tmpdir(),'cloudtv-go-'));
  try {
    const binary = join(temp,'server.test'+(process.platform==='win32'?'.exe':''));
    const build=spawnSync('go',['test','-c','-o',binary],{cwd:here,stdio:'inherit'});
    if (build.status!==0) throw new Error('Go test build failed');
    for(const folder of ['worker/src','shared','contracts','node_modules/hono','migrations']) {
      cpSync(join(web,folder),join(temp,folder),{recursive:true});
    }
    const selected=process.argv.slice(2).filter(arg=>!arg.startsWith('--'));
    for(const name of (selected.length?selected:suites)){
      if(!suites.includes(name) && !androidSuites.includes(name)) throw new Error('Unknown suite '+name);
      console.log('\nGo HTTP + SQLite / '+name);
      const args=['--import',import.meta.url,join(web,'tests',name+'.mjs')];
      if(androidSuites.includes(name)) args.push('--no-write');
      if(process.argv.includes('--browser')) args.push('--browser');
      const result=spawnSync(process.execPath,args,{cwd:temp,stdio:'inherit',timeout:180000,
        env:{...process.env,GO_TEST_BINARY:binary,NODE_PATH:join(web,'node_modules')}});
      if(result.status!==0) process.exitCode=1;
    }
  } finally {
    rmSync(temp,{recursive:true,force:true,maxRetries:5});
  }
} else {
  process.once('exit', () => {
    if (!goResponses) {
      console.error('Suite completed without a Go HTTP response');
      process.exitCode=1;
    }
  });
  registerHooks({ resolve(name, ctx, next) {
    if(name==='miniflare') return {url:import.meta.url,shortCircuit:true};
    return next(name,ctx);
  }});
}
