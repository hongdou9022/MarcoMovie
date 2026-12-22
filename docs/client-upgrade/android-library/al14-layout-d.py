"""Disposable layout D. Read repository source and migrations, never any real DB or server."""
from contextlib import ExitStack
from pathlib import Path
from types import SimpleNamespace
import hashlib
import json
import runpy
import shutil
import sqlite3
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
WEB = HERE.parents[2] / 'web'
C = SimpleNamespace(**runpy.run_path(str(HERE / 'al14-cutover.py')))


def header(fields):
    # Only values copied from the original immutable ID, media and natural key.
    return "'{'||" + "||','||".join(f"""'"{name}":'||json_quote({expression})""" for name, expression in fields)


N0, N1, N2 = (f"json_extract(natural,'$[{i}]')" for i in range(3))
SOURCE = header([('sourceId','key'), ('mediaId','media'), ('lineId',N0), ('vodId',N1), ('editionId',N2)])
PROGRESS = header([('progressId','key'), ('mediaId','media'), ('editionId',N1), ('episodeId',N2)])
# A null stored_media reconstructs the *whole* ID. Never derive one from a prefix.
OWNER = """stored_media TEXT,media TEXT GENERATED ALWAYS AS (CASE WHEN stored_media IS NOT NULL THEN stored_media
 WHEN kind='progress' THEN json_extract(natural,'$[0]') ELSE key END) VIRTUAL NOT NULL""".replace('\n','')
STORE = """CASE WHEN kind='progress' THEN CASE WHEN json_valid(natural)
            THEN CASE WHEN json_extract(natural,'$[0]')=media THEN NULL ELSE media END ELSE media END
            WHEN media=key THEN NULL ELSE media END"""
PREFIX = f"CASE kind WHEN 'source' THEN {SOURCE} WHEN 'progress' THEN {PROGRESS} END"
# A JSON value never begins with a comma. Keep a complete original value on every mismatch.
PACK = f"""CASE WHEN kind IN ('source','progress') AND body IS NOT NULL AND json_valid(natural)
           THEN CASE WHEN substr(body,1,length({PREFIX})+1)=({PREFIX})||','
                     THEN substr(body,length({PREFIX})+1) ELSE body END ELSE body END"""
EXPAND = f"""payload TEXT CHECK((deleted=1)=(payload IS NULL)),
             body TEXT GENERATED ALWAYS AS (CASE WHEN substr(payload,1,1)=',' AND kind IN ('source','progress')
             THEN ({PREFIX})||payload ELSE payload END) VIRTUAL CHECK(body IS NULL OR json_valid(body))"""
EXPAND = ' '.join(EXPAND.split())


def replace_once(s, old, new):
    if s.count(old) != 1:
        raise ValueError(f'Fixture no longer matches the source layout: {old}')
    return s.replace(old,new)


def schema(sql):
    sql = replace_once(sql,'media TEXT NOT NULL,natural TEXT NOT NULL',OWNER+',natural TEXT NOT NULL')
    return replace_once(sql, 'body TEXT CHECK(body IS NULL OR json_valid(body))', EXPAND)


def accounting(sql):
    return replace_once(sql, 'AFTER UPDATE OF body,deleted', 'AFTER UPDATE OF payload,deleted,key,stored_media,natural,kind')


class Destination(sqlite3.Connection):
    """Adapt only the candidate side of C's existing lock/rollback/copy drill."""
    def execute(self, sql, parameters=(), /):
        if sql=='PRAGMA table_info("library_entities")':
            # The parent drill needs the logical copy/digest projection, not the packed column.
            sql = """SELECT cid,name,type,"notnull",dflt_value,pk FROM pragma_table_xinfo('library_entities')
                     WHERE name NOT IN ('stored_media','payload','identity_size') ORDER BY cid"""
        elif sql.startswith('CREATE TABLE library_entities('):
            sql = schema(sql)
        elif sql.startswith('CREATE TRIGGER library_identity_update '):
            sql = accounting(sql)
        elif sql.startswith('INSERT INTO main."library_entities"('):
            insert, select = sql.split(' SELECT ')
            insert = replace_once(insert,'"media"','"stored_media"')
            select = replace_once(select,'"media"',STORE)
            sql = replace_once(insert, '"body"', '"payload"')+' SELECT '+replace_once(select,'"body"',PACK)
        elif sql=='CREATE INDEX library_by_media ON library_entities(media,kind)':
            sql='CREATE INDEX library_by_media ON library_entities(user_id,media,kind)'
        elif sql.startswith('UPDATE library_entities SET body=?'):
            # C's synthetic replay stores one raw JSON row. Real Worker writes use the codec below.
            sql = replace_once(sql,'SET body=?','SET payload=?')
        return super().execute(sql, parameters)

    def executemany(self, sql, parameters, /):
        if sql.startswith('INSERT INTO library_entities('):
            sql = replace_once(sql,',deleted,body)',',deleted,payload)')
            sql = replace_once(sql,',media,natural,',',stored_media,natural,')
            parameters = [(u,k,None if json.loads(n)[0]==m else m,n,rev,at) for u,k,m,n,rev,at in parameters]
        return super().executemany(sql,parameters)


class ReorderedSource(sqlite3.Connection):
    """Stress the lossless fallback using the same records in a different field order."""
    def executemany(self, sql, parameters, /):
        if sql.startswith('INSERT INTO library_entities('):
            rows = []
            for user,kind,key,media,natural,body in parameters:
                if kind=='source' and key[0] in '01':
                    body = C.encode(dict(reversed(list(json.loads(body).items()))))
                rows.append((user,kind,key,media,natural,body))
            parameters = rows
        return super().executemany(sql,parameters)


def inspect(db, devices, mixed):
    u = devices[0][0]
    m = db.execute("SELECT media FROM library_entities WHERE user_id=? AND kind='media' LIMIT 1",(u,)).fetchone()[0]
    packed = db.execute("""SELECT kind,count(*),sum(substr(payload,1,1)=','),sum(length(CAST(body AS blob))-length(CAST(payload AS blob)))
           FROM library_entities WHERE kind IN ('source','progress') AND deleted=0 GROUP BY kind""").fetchall()
    raw = db.execute("SELECT count(*) FROM library_entities WHERE kind='source' AND substr(key,1,1) IN ('0','1')").fetchone()[0] if mixed else 0
    assert len(packed)==2 and all(count-short==(1 if kind=='progress' else raw) for kind,count,short,_ in packed)
    assert db.execute("""SELECT count(*) FROM library_state s WHERE identity_bytes !=
          (SELECT sum(identity_size) FROM library_entities e WHERE e.user_id=s.user_id)""").fetchone()==(0,)
    tests = {
        'source': ("SELECT key FROM library_entities WHERE user_id=? AND kind='source' AND natural=?",
                   (u,C.encode(['fixture-0','up-0','main'])),'library_natural'),
        'progress': ("SELECT key FROM library_entities WHERE user_id=? AND kind='progress' AND natural=?",
                     (u,C.encode([m,'main','e1'])),'library_natural'),
        'page': ("SELECT kind,key,rev,deleted,body FROM library_entities WHERE user_id=? AND rev>? AND rev<=? ORDER BY rev,kind,key LIMIT 100",
                 (u,0,8),'library_page'),
        'scope': ("""SELECT key FROM library_entities WHERE user_id=? AND kind='source' AND deleted=0
                  AND json_extract(body,'$.scope.kind')<>'whole' AND json_extract(body,'$.lineId')=?
                  AND json_extract(body,'$.vodId')=? AND json_extract(body,'$.editionId')=?""",
                  (u,'fixture-0','up-0','main'),'library_source_scope'),
        'media': ("""SELECT key FROM library_entities INDEXED BY library_by_media
                   WHERE user_id=? AND media=? AND deleted=0 AND kind IN ('progress','history','source')""",
                  (u,m),'library_by_media')
    }
    plans = {}
    for label,(query, args, index) in tests.items():
        plan = [x[3] for x in db.execute('EXPLAIN QUERY PLAN '+query,args)]
        assert any(index in x and 'SEARCH' in x for x in plan), (label,plan)
        plans[label] = plan
    assert 'user_id=? AND media=?' in plans['media'][0]
    compact = dict(db.execute("SELECT kind,count(*) FROM library_entities WHERE stored_media IS NULL GROUP BY kind"))
    return dict(packedRows=packed,derivedMedia=compact,legacySourcesReordered=raw,plans=plans)


def capacity(small, daily, mixed):
    with tempfile.TemporaryDirectory(prefix='al14-d-local-') as tmp, ExitStack() as conns:
        files = C.Files(Path(tmp).resolve())
        assert shutil.disk_usage(tmp).free > 2*1024**3

        def connect(name):
            assert name.parent==files.base
            cls = Destination if name.name=='target.sqlite' else ReorderedSource if mixed else sqlite3.Connection
            db=sqlite3.connect(name.as_uri(),uri=True,timeout=0,factory=cls)
            conns.callback(db.close)
            db.execute('PRAGMA foreign_keys=ON')
            db.execute('PRAGMA cache_size=-4096')
            db.execute('PRAGMA temp_store=MEMORY')
            db.execute('PRAGMA threads=0')
            assert db.execute('PRAGMA journal_mode').fetchone()==('delete',)
            return db

        source = connect(files.base/'source.sqlite')
        files.watch(source,'seed')
        accounts, titles = (2,100) if small else (10,5000)
        devices, key = C.seed(source,accounts,titles,files)
        files.sample('seed')
        files.watch(source,'copy')
        target, drill = C.switch(files,connect,source,devices,key)
        sizes = [] if small else C.retention(files,target,devices,daily)
        return dict(sqlite=sqlite3.sqlite_version,accounts=accounts,titlesPerAccount=titles,
                    drill=drill,sampledVisiblePeaks=files.peaks,batchesPerDay=0 if small else daily,
                    retainedRowsSensitivity=sizes,**inspect(target,devices,mixed))



# Writer-only changes in a temporary Worker. Keep full JSON when the tuple is not canonical.
CODEC = r'''
function mediaFor(r:Row) {
 if (r.kind!=="progress") return r.media===r.key?null:r.media;
 try {
  const parts=JSON.parse(r.natural);
  return Array.isArray(parts)&&parts[0]===r.media?null:r.media;
 } catch {return r.media}
}
function payloadFor(r:Row) {
 if (!r.body) return null;
 const raw=JSON.stringify(r.body);
 if((r.kind!=="source" && r.kind!=="progress") || !r.natural.startsWith("[") || r.natural.includes("\\u"))return raw;
 try{
  const v=JSON.parse(r.natural);
  if(!Array.isArray(v)||v.length<3||!v.slice(0,3).every(k=>typeof k==="string"))return raw;
  const head=r.kind==="source"
    ? {sourceId:r.key,mediaId:r.media,lineId:v[0],vodId:v[1],editionId:v[2]}
    : {progressId:r.key,mediaId:r.media,editionId:v[1],episodeId:v[2]};
  const prefix=JSON.stringify(head).slice(0,-1);
  return raw.startsWith(prefix+",")?raw.slice(prefix.length):raw;
 }catch{return raw}
}
'''


def scratch_web(web):
    """Never edit the real Worker, migrations or tests. Everything here is a disposable copy."""
    assert web.parent.name.startswith('al14-layout-d-') and not web.exists()
    for path in ('migrations','worker/src','contracts'):
        shutil.copytree(WEB/path,web/path)
    shutil.copy2(WEB/'tsconfig.json',web)
    tests = web/'tests'
    tests.mkdir()
    for source in (WEB/'tests').glob('library-*.mjs'):
        shutil.copy2(source,tests)
    for f in ('library.integration.mjs','library-storage.py'):
        shutil.copy2(WEB/'tests'/f,tests)
    docs = web.parent/'docs/client-upgrade'
    (docs/'web-sync').mkdir(parents=True)
    (docs/'android-library/al14-evidence').mkdir(parents=True)
    shutil.copy2(HERE.parent/'web-sync/capacity-evidence-local.json', docs/'web-sync')

    v1 = web/'migrations/0007_library.sql'
    sql = schema(v1.read_text('utf8'))
    sql = replace_once(sql,'CHECK((deleted=1)=(body IS NULL))) WITHOUT ROWID;', 'CHECK((deleted=1)=(body IS NULL)));')
    sql = replace_once(sql,'CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural);',
                       "CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural) WHERE kind='source' OR kind='progress';")
    assert 'CREATE INDEX library_by_media ON library_entities(user_id,media,kind);' in sql
    for label, clause in [('insert','BEFORE INSERT'),('update','BEFORE UPDATE OF key,natural,kind')]:
        sql += f"\nCREATE TRIGGER scratch_natural_{label} {clause} ON library_entities WHEN NEW.kind NOT IN ('source','progress') AND NEW.natural<>NEW.key BEGIN SELECT RAISE(ABORT,'natural_key_invariant'); END;\n"
    v1.write_text(sql,'utf8')
    v2 = web/'migrations/0008_library_identity.sql'
    v2.write_text(accounting(v2.read_text('utf8')),'utf8')
    lib = web/'worker/src/library'
    model = lib/'model.ts'
    model.write_text(replace_once(model.read_text('utf8'),'unpack=(r:any):Row=>', 'unpack=({stored_media,payload,...r}:any):Row=>'),'utf8')
    maintenance = lib/'maintenance.ts'
    maintenance.write_text(replace_once(maintenance.read_text('utf8'),'deleted=1,body=NULL','deleted=1,payload=NULL'),'utf8')
    service = lib/'service.ts'
    s = service.read_text('utf8')
    for old,new in [
        ('const UPSERT=',CODEC+'\nconst UPSERT='),
        ('kind,key,media,natural,rev,at,deleted,body,writer,clear_rev','kind,key,stored_media,natural,rev,at,deleted,payload,writer,clear_rev'),
        ('SET media=excluded.media','SET stored_media=excluded.stored_media'),
        ('body=excluded.body','payload=excluded.payload'),
        ('SET body=NULL','SET payload=NULL'),
        ('SET body=?,rev=?','SET payload=?,rev=?'),
        ('JSON.stringify(r.body),r.rev','payloadFor(r),r.rev'),
        ('q(UPSERT,u,JSON.stringify(list))','q(UPSERT,u,JSON.stringify(list.map(r=>({...r,media:mediaFor(r),body:payloadFor(r)}))))')
    ]:
        s = replace_once(s,old,new)
    service.write_text(s,'utf8')
    # Only fixture INSERTs bypass the Worker. Adapt their write column without changing test assertions.
    bounds = tests/'library-identity-boundaries.mjs'
    bounds.write_text(replace_once(bounds.read_text('utf8'),'key,media,natural,rev,at,deleted,body)','key,stored_media,natural,rev,at,deleted,payload)'),'utf8')
    suite = tests/'library-identity-capacity.mjs'
    text = suite.read_text('utf8')
    start = text.index(' const ins="INSERT INTO library_entities')
    end = text.index('\n',start)
    ins = f"""INSERT INTO library_entities(user_id,kind,key,stored_media,natural,rev,at,deleted,payload,writer)
        SELECT owner,kind,key,{STORE},natural,1,tm,0,{PACK},writer FROM
        (SELECT ? AS owner,json_extract(value,'$[0]') AS kind,json_extract(value,'$[1]') AS key,
        json_extract(value,'$[2]') AS media,json_extract(value,'$[3]') AS natural,? AS tm,
        json_extract(value,'$[4]') AS body,json_extract(value,'$[5]') AS writer FROM json_each(?))"""
    text = text[:start]+' const ins='+json.dumps(ins)+';'+text[end:]
    text = replace_once(text," backup.DBBytes=await size();",
        """ assert.equal((await sql("SELECT count(*) n FROM library_entities WHERE substr(payload,1,1)=','")).results[0].n,75000);
 backup.DBBytes=await size();""")
    suite.write_text(text,'utf8')
    (tests/'layout-d.mjs').write_text(PROBE,'utf8')

PROBE = r'''
import assert from 'node:assert/strict';
import {fixture,uid,media,tick,sqlLine} from './library-harness.mjs';

const users=[uid(),uid()],x=await fixture({identityAccounts:users}),id=uid();
const lineId='样本"院线',vodId='第1季🎬"剧',editionId='main',episodeId='s01e02';
const root='/api/v2/me/library/',h={'X-Library-Schema':'2'};
const ok=r=>{assert.equal(r.status,200,JSON.stringify(r.data));return r.data};
try {
  await sqlLine(x.db,lineId);
  for(const [idx,u] of users.entries()){
    await x.user('vip',u);
    const dev=await x.device(u), sid=uid();
    const pos=4000+idx;
    const operations=[
      media(id,'同一编号 '+idx),
      {type:'source.bind',mediaId:id,mediaRevision:0,baseRevision:0,lineId,vodId,editionId,matchType:'confirmed',
        scope:{kind:'whole'},mapping:{formatVersion:1,mode:'identity',segments:[],exceptions:[]},evidence:['manual'],ruleVersion:1},
      {type:'history.update',mediaId:id,baseRevision:0,lineId,episodeId,editionId,sourceOpIndex:1},
      tick(id,sid,0,1,pos,{sourceOpIndex:1})];
    const first=ok(await x.request(root+'sync','POST',{schemaVersion:2,cursor:0,deviceSeq:1,batchId:uid(),operations},dev,h));
    const source=first.changes.find(c=>c.kind==='source');
    assert.deepEqual([source.value.vodId,source.value.lineId],[vodId,lineId]);
    const more=tick(id,sid,1,2,pos+1000,{sourceId:source.key,sourceRevision:source.revision});
    ok(await x.request(root+'sync','POST',{schemaVersion:2,cursor:1,deviceSeq:2,batchId:uid(),operations:[more]},dev,h));
    const stored=(await x.db.prepare("SELECT kind,body,payload FROM library_entities WHERE user_id=? AND media=? AND kind IN ('source','progress')").bind(u,id).all()).results;
    assert.equal(stored.length,2);
    for(const row of stored){assert.equal(row.payload[0],',');assert.ok(JSON.parse(row.body).mediaId===id)}
    const quota=await x.db.prepare('SELECT sum(identity_size) measured FROM library_entities WHERE user_id=?').bind(u).first();
    const state=ok(await x.request(root+'state','GET',undefined,dev,h));
    assert.ok(quota.measured>0 && state.identityBytes===quota.measured);
  }
  for(const [idx,u] of users.entries()){
    const dev=await x.device(u,'android_tv');
    const rows=ok(await x.request(root+'snapshot','GET',undefined,dev,h)).changes;
    assert.equal(rows.length,4);
    assert.equal(rows.find(r=>r.kind==='progress').value.positionMs,5000+idx);
    assert.equal(rows.find(r=>r.kind==='media').value.title,'同一编号 '+idx);
    assert.equal(rows.find(r=>r.kind==='source').value.vodId,vodId);
    assert.ok(!JSON.stringify(rows).includes('payload')&&!JSON.stringify(rows).includes('stored_media'));
  }
  const u=users[0];
  const plan=await x.db.prepare("EXPLAIN QUERY PLAN SELECT key FROM library_entities WHERE user_id=? AND media=? AND kind='source'").bind(u,id).all();
  assert.ok(plan.results.some(r=>r.detail.includes('library_by_media')&&r.detail.includes('user_id=? AND media=?')));
  const missing=await x.db.prepare("SELECT count(*) n FROM library_entities WHERE stored_media IS NULL AND kind='progress'").first();
  assert.equal(missing.n,2);
  const duplicate="INSERT INTO library_entities(user_id,kind,key,stored_media,natural,rev,at,deleted,payload) SELECT user_id,kind,?,media,natural,rev,at,deleted,payload FROM library_entities WHERE user_id=? AND kind=?";
  for(const kind of ['source','progress'])
    await assert.rejects(x.db.prepare(duplicate).bind(uid(),u,kind).run(), /UNIQUE/);
  await assert.rejects(x.db.prepare("UPDATE library_entities SET natural=? WHERE user_id=? AND kind='media'").bind(uid(),u).run(), /natural_key_invariant/);
  console.log('PASS packed v2 wire, quoted Unicode, quota, natural keys, same UUID isolated across accounts');
} finally {await x.close()}
'''


def fallback_probe():
    """Check the import expressions on legacy shapes not represented by the bulk seed."""
    rows = []
    for kind in ('source','progress'):
        attrs = dict(sourceId='id',mediaId='m',lineId='剧"场',vodId='季🎬',editionId='main',
                     scope={'kind':'absolute','from':1,'to':24}) if kind=='source' else dict(
                     progressId='id',mediaId='m',editionId='main',episodeId='s01-e001',positionMs=1234)
        nat = C.encode(['剧"场','季🎬','main','range-1-24'] if kind=='source' else ['m','main','s01-e001'])
        raw = C.encode(attrs)
        for natural, text, fits in [(nat,raw,True),(nat,' '+raw,False),
                                    (nat,C.encode({'newField':42,**attrs}),False),
                                    (nat,C.encode({**attrs,'newField':42}),True),
                                    (nat,C.encode(dict(reversed(list(attrs.items())))),False),
                                    ('retired:id',raw,False),(nat,None,False)]:
            rows.append((kind,'id','m',natural,text,int(text is None),fits))
    with ExitStack() as stack:
        db = sqlite3.connect(':memory:')
        stack.callback(db.close)
        db.execute('CREATE TABLE original(kind,key,media,natural,body,deleted,fits)')
        db.execute('CREATE TABLE dest(kind,key,'+OWNER+',natural TEXT,deleted INTEGER,'+EXPAND+')')
        db.executemany('INSERT INTO original VALUES(?,?,?,?,?,?,?)',rows)
        db.execute(f'INSERT INTO dest(kind,key,stored_media,natural,deleted,payload) SELECT kind,key,{STORE},natural,deleted,{PACK} FROM original')
        actual = db.execute("SELECT kind,key,media,natural,body,deleted,coalesce(substr(payload,1,1)=',',0) FROM dest ORDER BY rowid").fetchall()
        assert actual==rows
        return len(rows)


def run_web(test):
    # A temporary sibling below web for ESM resolution, without wrangler state or config.
    with tempfile.TemporaryDirectory(prefix='al14-layout-d-',dir=WEB) as tmp:
        web = Path(tmp)/'web'
        scratch_web(web)
        suites = ['library-contract.test.mjs','library.integration.mjs','library-races.mjs',
                  'library-identity.integration.mjs','library-identity-boundaries.mjs',
                  'library-identity-rollout.mjs','library-edition-clear.mjs','layout-d.mjs']
        if test=='--worker':
            suites += ['library-identity-capacity.mjs','al14-capacity.mjs']
        elif test=='--metrics':
            suites = ['library-identity-capacity.mjs','al14-capacity.mjs']

        def command(*args):
            p = subprocess.run(['node',*args],cwd=web,encoding='utf8',capture_output=True,timeout=600)
            if p.returncode:
                raise RuntimeError(f'{args[0]} failed: '+(p.stdout+p.stderr)[-1400:])
            return p.stdout
        hash_file = lambda p:hashlib.sha256(p.read_bytes()).hexdigest()
        service = 'worker/src/library/service.ts'
        result = dict(baseServiceSha256=hash_file(WEB/service),tempServiceSha256=hash_file(web/service),
                      exactRoundTrips=fallback_probe(),passed=[])
        command(WEB/'node_modules/typescript/bin/tsc','-p','tsconfig.json')
        result['passed'].append('tsc')
        for name in suites:
            if name=='al14-capacity.mjs':
                metrics=json.loads(command(HERE/name,'--web-root',web))
                assert metrics['serviceSha256']==result['tempServiceSha256']
                result['events']=[dict(mode=t['mode'],measured=t['measured'],modeled=t['modeled'],
                                       events=t['requests']) for t in metrics['modes']]
                result['coldStart']=[t['requests'] for t in metrics['coldStart']]
            else:
                command('tests/'+name)
                if name=='library-identity-capacity.mjs':
                    cap=json.loads((web/'artifacts/al14-identity-capacity.json').read_text('utf8'))
                    result['snapshot']=cap['allDeviceSnapshot']
                    result['peak']={k:max(v[k]['max'] for v in cap['routeMetrics'].values())
                                    for k in ['queries','rows_read','rows_written','responseBytes']}
                    result['mappingReadPeak']=cap['routeMetrics']['mapping_update']['rows_read']['max']
                    result['existingEpisodeCosts']={k:{n:cap['routeMetrics'][k][n]['mean']
                        for n in ('queries','rows_read','rows_written')} for k in (
                            'start_existing_episode','completed_then_actual_next_start','pause_or_exit','replay','takeover')}
            result['passed'].append(name)
        return result


if __name__=='__main__':
    if not __debug__ or len(sys.argv)>2 or sys.argv[1:] not in ([],['--smoke'],['--batched'],['--mixed'],['--worker'],['--metrics'],['--tests']):
        raise SystemExit('Expected al14-layout-d.py [--batched | --mixed | --worker | --tests | --metrics | --smoke] without -O')
    opt = sys.argv[1] if len(sys.argv)>1 else ''
    out = run_web(opt) if opt in ('--worker','--metrics','--tests') else capacity(
        opt=='--smoke',950 if opt in ('--batched','--mixed') else 2360,opt=='--mixed')
    print(json.dumps(out,indent=2))
