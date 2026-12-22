"""Offline AL14 drill. No input DB path, deployment, external process or network.
Only the v2 schema is read from the repository. The progress journal is a test model.
"""
from contextlib import ExitStack
from pathlib import Path
import hashlib
import json
import random
import shutil
import sqlite3
import sys
import tempfile
import time
import uuid

MIGRATIONS = Path(__file__).resolve().parents[3] / 'web/migrations'
DAY = 86_400_000
GATE = 350_000_000
rng = random.Random(1467)
uid = lambda: str(uuid.UUID(int=rng.getrandbits(128), version=4))
encode = lambda x: json.dumps(x, ensure_ascii=False, separators=(',', ':'))


class Files:
    """Sample visible file lengths inside the private directory, including SQLite sidecars."""
    def __init__(self, base):
        self.base, self.peaks, self.last = base, {}, 0

    def sample(self, stage):
        sizes = {f.name: f.stat().st_size for f in self.base.iterdir() if f.is_file()}
        total = sum(sizes.values())
        if total > self.peaks.get(stage, {}).get('bytes', 0):
            self.peaks[stage] = dict(bytes=total, files=sizes)
        return sizes

    def watch(self, conn, stage):
        def trace():
            now = time.monotonic()
            if now - self.last >= .02:
                self.sample(stage)
                self.last = now
            return 0
        conn.set_progress_handler(trace, 100_000)


def seed(db, accounts, titles, files):
    # Same live mix and UTF-8 extension as web/tests/library-identity-restore.py.
    for n in range(1, 9):
        db.executescript(next(MIGRATIONS.glob(f'{n:04}_*.sql')).read_text('utf-8'))
    users = []
    sql = """INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body)
             VALUES(?,?,?,?,?,1,0,0,?)"""
    for i in range(accounts):
        u = uid()
        users.append(u)
        db.execute("INSERT INTO users(id,username,role,password_hash,created_at) VALUES(?,?,'vip','fixture',0)", (u,u))
        db.execute("""INSERT INTO library_state(user_id,revision,favorites,pinned,history,progress,schema_version)
                      VALUES(?,2,?,10,?,?,2)""", (u,min(titles,500),min(titles,200),titles))
        rows = []
        for j in range(titles):
            m, session = uid(), uid()
            def add(k, key, natural, **body):
                rows.append((u,k,key,m,natural,encode(body)))
            add('media',m,m,mediaId=m,title=f'Fixture {j}',year=None,season=1,mediaType='series',externalIds={})
            if j == 0:
                alias = uid()
                add('alias',alias,alias,mediaId=alias,targetMediaId=m)
            if j < 500:
                add('favorite',m,m,mediaId=m,addedAt=0,pinnedRank=j+1 if j<10 else None)
            if j < 200:
                add('history',m,m,mediaId=m,editionId='main',episodeId='e1',lineId=None,watchedAt=0,hidden=False)
            key = uid()
            if i == j == 0:
                anchor = key
            add('progress',key,encode([m,'main','e1']),progressId=key,mediaId=m,editionId='main',episodeId='e1',
                positionMs=9000,durationMs=50000,completed=False,playSessionId=session,sessionSeq=1,intentRevision=1)
            for k in range(5):
                source, line, vod = uid(), f'fixture-{k}', f'up-{j}'
                add('source',source,encode([line,vod,'main']),sourceId=source,mediaId=m,lineId=line,
                    vodId=vod,editionId='main',matchType='confirmed')
            if len(rows)>700:
                db.executemany(sql,rows)
                rows.clear()
                time.sleep(.003)
        db.executemany(sql,rows)
        files.sample('seed')
        db.commit()
    profile = encode({'aliases':[str(i)+'A'*180 for i in range(5)],'cast':[str(i)+'B'*138 for i in range(5)]})
    devices = []
    for u in users:
        db.execute("UPDATE library_entities SET body=json_set(body,'$.profile',json(?)) WHERE user_id=? AND kind='media'", (profile,u))
        for kind in ('android_phone','android_pad','android_tv'):
            device = uid()
            devices.append((u,device))
            db.execute('INSERT INTO devices(id,user_id,installation,kind,last_seen) VALUES(?,?,?,?,0)',(device,u,uid(),kind))
        files.sample('seed')
        db.commit()
    assert db.execute('SELECT DISTINCT identity_bytes FROM library_state').fetchall() == [(1664*titles,)]
    return devices, anchor


def copied(src, dest, filename, files):
    # Match the independent-database candidate C from web/tests/library_fresh_cutover.py.
    schema = src.execute("""SELECT type,name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'
                             AND sql IS NOT NULL ORDER BY rowid""").fetchall()
    assert not src.execute("SELECT 1 FROM library_entities WHERE kind NOT IN ('source','progress') AND key<>natural LIMIT 1").fetchone()
    dest.execute('PRAGMA foreign_keys=OFF')
    dest.execute('ATTACH DATABASE ? AS original', (filename.as_uri()+'?mode=ro',))
    tables = {}
    for typ, name, sql in schema:
        if typ == 'table':
            if name == 'library_entities':
                assert ' WITHOUT ROWID' in sql
                sql = sql.replace(' WITHOUT ROWID','',1)
            dest.execute(sql)
            tables[name] = ','.join('"'+r[1]+'"' for r in dest.execute(f'PRAGMA table_info("{name}")'))
    dest.execute('BEGIN')
    for name, cols in tables.items():
        dest.execute(f'INSERT INTO main."{name}"({cols}) SELECT {cols} FROM original."{name}"')
    for typ, name, sql in schema:
        if typ in ('view','index'):
            if name=='library_natural':
                sql = "CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural) WHERE kind='source' OR kind='progress'"
            elif name=='library_by_media':
                sql = "CREATE INDEX library_by_media ON library_entities(media,kind)"
            dest.execute(sql)
    for typ, name, sql in schema:
        if typ=='trigger':
            dest.execute(sql)
    for label, clause in [('insert','BEFORE INSERT'),('update','BEFORE UPDATE OF key,natural,kind')]:
        dest.execute(f"""CREATE TRIGGER scratch_natural_{label} {clause} ON library_entities
            WHEN NEW.kind NOT IN ('source','progress') AND NEW.natural<>NEW.key
            BEGIN SELECT RAISE(ABORT,'natural_key_invariant'); END""")
    files.sample('copy')
    dest.commit()
    dest.execute('DETACH DATABASE original')
    dest.execute('PRAGMA foreign_keys=ON')
    assert dest.execute('PRAGMA quick_check').fetchall() == [('ok',)]
    assert not dest.execute('PRAGMA foreign_key_check').fetchone()
    return tables


def digest(db, tables):
    # Stable within this process. Compare every stored column, not generated values or rowids.
    h = hashlib.sha256()
    n = 0
    for table, cols in tables.items():
        keys = sorted((r[5],r[1]) for r in db.execute(f'PRAGMA table_info("{table}")') if r[5])
        order = ','.join('"'+k+'"' for _,k in keys) or cols
        h.update(table.encode())
        for row in db.execute(f'SELECT {cols} FROM "{table}" ORDER BY {order}'):
            h.update(repr(row).encode())
            h.update(b'\n')
            n += 1
    return n, h.hexdigest()


def busy(conn):
    # An actual second connection attempts to obtain write ownership, without a timing race.
    try:
        conn.execute('BEGIN IMMEDIATE')
    except sqlite3.OperationalError as err:
        assert err.sqlite_errorcode == sqlite3.SQLITE_BUSY
        return
    conn.rollback()
    raise AssertionError('writer was not fenced')


class Conflict(Exception):
    pass


def play(db, event):
    """One session on one synthetic progress row. Not the Worker API or a recovery protocol."""
    assert db.in_transaction
    u, dev, batch, seq, key, sid, pos = event
    checksum = hashlib.sha256(encode(event).encode()).hexdigest()
    receipt = db.execute("""SELECT seq,digest FROM library_operations
                            WHERE user_id=? AND device_id=? AND batch_id=?""",(u,dev,batch)).fetchone()
    if receipt:
        if receipt != (seq,checksum):
            raise Conflict('batch reused')
        return 'replayed'
    old = db.execute('SELECT seq FROM library_devices WHERE user_id=? AND device_id=?',(u,dev)).fetchone()
    if seq != (old or [0])[0]+1:
        raise Conflict('sequence gap')
    rev = db.execute('SELECT revision FROM library_state WHERE user_id=?',(u,)).fetchone()[0]+1
    assert rev==seq+2
    row = db.execute("""SELECT body FROM library_entities WHERE user_id=? AND kind='progress' AND key=?""",(u,key)).fetchone()
    progress = json.loads(row[0])
    if seq==1:
        assert pos==progress['positionMs']
        progress.update(playSessionId=sid,intentRevision=rev)
    else:
        assert sid==progress['playSessionId'] and pos>progress['positionMs']
    progress.update(positionMs=pos,sessionSeq=seq)
    db.execute("UPDATE library_entities SET body=?,writer=?,rev=?,at=? WHERE user_id=? AND kind='progress' AND key=?",
               (encode(progress),dev,rev,seq,u,key))
    db.execute('UPDATE library_state SET revision=? WHERE user_id=?',(rev,u))
    db.execute("""INSERT INTO library_devices VALUES(?,?,?,?,?,?,0,1)
                  ON CONFLICT(user_id,device_id) DO UPDATE SET seq=excluded.seq,last_batch_id=excluded.last_batch_id,
                  last_digest=excluded.last_digest,last_applied_revision=excluded.last_applied_revision,accepted=accepted+1""",
               (u,dev,seq,batch,checksum,rev))
    db.execute("INSERT INTO library_operations VALUES(?,?,?,?,?,?,'[]',?)",(u,dev,batch,seq,checksum,rev,7*DAY))
    return 'applied'


def checkpoint(db):
    return db.execute("""SELECT revision, (SELECT sum(seq) FROM library_devices), (SELECT count(*) FROM library_operations)
                         FROM library_state WHERE revision>2""").fetchone()


def switch(files, connect, source, devices, key):
    origin = files.base/'source.sqlite'
    writer, target = connect(origin), connect(files.base/'target.sqlite')
    files.watch(target,'copy')
    sid = uid()
    pending = [(*devices[0],uid(),i,key,sid,pos) for i,pos in enumerate((9000,14000,18000),1)]
    log = files.base/'synthetic-queue.json'
    log.write_text(encode(pending),'utf-8')
    writer.execute('BEGIN IMMEDIATE')
    assert play(writer,pending[0])=='applied'
    busy(source)                  # wait for the first writer; reject a premature cutover
    writer.commit()              # original response lost
    source.execute('BEGIN IMMEDIATE')
    busy(writer)                 # a new batch cannot reach the old database under this lock
    assert checkpoint(source)==(3,1,1)
    tables = copied(source,target,origin,files)
    busy(writer)
    copied_rows, initial = digest(target,tables)
    assert (copied_rows,initial)==digest(source,tables)
    before = files.sample('copy')

    files.watch(target,'replay')
    files.watch(source,'replay')
    journal = json.loads(log.read_text('utf-8'))
    target.execute('BEGIN IMMEDIATE')
    changes = target.total_changes
    assert play(target,journal[0])=='replayed' and target.total_changes==changes
    try:
        play(target,journal[0][:-1]+[11000])
        raise AssertionError('batch payload changed')
    except Conflict as error:
        assert str(error)=='batch reused'
    for event in journal[1:]:
        assert play(target,event)=='applied'
        files.sample('replay')
        target.commit()
        target.execute('BEGIN IMMEDIATE')
    busy(connect(files.base/'target.sqlite'))
    assert checkpoint(target)==(5,3,3) and checkpoint(source)==(3,1,1)
    # A direct fallback would lose two accepted batches. Reconcile before releasing either lock.
    source.execute('SAVEPOINT missing')
    try:
        play(source,journal[2])
        raise AssertionError('missing batch was accepted')
    except Conflict as error:
        assert str(error)=='sequence gap'
    source.execute('ROLLBACK TO missing')
    source.execute('RELEASE missing')
    source.execute('SAVEPOINT failed')
    assert play(source,journal[1])=='applied'
    assert checkpoint(source)==(4,2,2)
    source.execute('ROLLBACK TO failed')  # fail after one repaired row set
    source.execute('RELEASE failed')
    assert checkpoint(source)==(3,1,1)
    assert [play(source,e) for e in journal]==['replayed','applied','applied']
    assert checkpoint(source)==checkpoint(target)
    assert digest(source,tables)==digest(target,tables)
    assert not source.execute('PRAGMA foreign_key_check').fetchone()
    files.sample('replay')
    source.commit()
    assert checkpoint(writer)==(5,3,3)
    writer.execute('BEGIN IMMEDIATE')
    assert [play(writer,e) for e in journal]==['replayed']*3
    assert writer.execute("""SELECT json_extract(body,'$.positionMs') FROM library_entities
                             WHERE user_id=? AND kind='progress' AND key=?""",(devices[0][0],key)).fetchone()==(18000,)
    writer.commit()
    target.rollback()
    return target, dict(tables=len(tables), rowsMatchedAtCopy=copied_rows, copySizes=before,
        conflictingLocksObserved=4, duplicateReplayedWithoutWrite=True, alteredBatchRejected=True,
        acceptedAfterCopy=2, standbyRevisionBeforeReplay=3, activeRevisionBeforeReplay=5,
        skippedBatchRejected=True, partialRepairRolledBack=True, finalAllTableMatch=True,
        postCommitDuplicateReplays=3, finalRevision=5, finalPositionMs=18000)


def retention(files,db,devices,daily):
    # Capacity stress only. Keep live records fixed while varying retained rows independently.
    files.watch(db,'retention')
    result = []
    anchors = [(u,m) for u,m in db.execute("SELECT user_id,min(media) FROM library_entities WHERE kind='media' GROUP BY user_id")]
    def collect():
        files.sample('retention')
        db.commit()
        size = files.sample('retention')['target.sqlite']
        receipts = db.execute('SELECT count(*) FROM library_operations').fetchone()[0]
        tombs = db.execute('SELECT count(*) FROM library_entities WHERE deleted=1').fetchone()[0]
        result.append(dict(receipts=receipts,tombs=tombs,bytes=size,headroom=GATE-size))
    def receipts(start,end):
        batch = []
        for i in range(start,end):
            u,d = devices[i%len(devices)]
            batch.append((u,d,uid(),4+i,hashlib.sha256(str(i).encode()).hexdigest(),6+i,(1+i%7)*DAY))
        db.executemany("INSERT INTO library_operations VALUES(?,?,?,?,?,?,'[]',?)",batch)
    def tombs(start,end):
        batch = []
        for i in range(start,end):
            u,m = anchors[i%len(anchors)]
            batch.append((u,uid(),m,encode([m,'main','retired-'+str(i)]),6+i,(1+i%90)*DAY))
        db.executemany("""INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body)
                          VALUES(?,'progress',?,?,?,?,?,1,NULL)""",batch)
    collect()
    first = min(1640,daily)*7
    receipts(3,first)
    tombs(0,20*90)
    collect()
    if daily*7 > first:
        receipts(first,daily*7)
        collect()
    start = 1800
    for end in [*range(3600,19801,1800), *range(28800,64801,9000)]:
        tombs(start,end)
        collect()
        start = end
        time.sleep(.05)
    assert (result[-1]['receipts'],result[-1]['tombs'])==(daily*7,64800)
    return result


def main():
    if not __debug__ or sys.argv[1:] not in ([],['--smoke'],['--batched']):
        raise SystemExit('Run python -X utf8 al14-cutover.py [--smoke | --batched] without -O')
    small = '--smoke' in sys.argv
    daily = 950 if '--batched' in sys.argv else 2360
    accounts,titles = (2,100) if small else (10,5000)
    with tempfile.TemporaryDirectory(prefix='al14-local-cutover-') as tmp, ExitStack() as connections:
        files = Files(Path(tmp).resolve())
        if shutil.disk_usage(tmp).free < 2*1024**3:
            raise RuntimeError('Insufficient space for a temporary fixture')
        def connect(name):
            assert name.parent==files.base
            db = sqlite3.connect(name.as_uri(),uri=True,timeout=0)
            connections.callback(db.close)
            db.execute('PRAGMA foreign_keys=ON')
            db.execute('PRAGMA cache_size=-4096')
            db.execute('PRAGMA temp_store=MEMORY')
            db.execute('PRAGMA threads=0')
            assert db.execute('PRAGMA journal_mode').fetchone()==('delete',)
            return db
        source = connect(files.base/'source.sqlite')
        files.watch(source,'seed')
        devices, key = seed(source,accounts,titles,files)
        seeded = files.sample('seed')['source.sqlite']
        files.watch(source,'copy')
        target, drill = switch(files,connect,source,devices,key)
        sizes = [] if small else retention(files,target,devices,daily)
        return dict(scope='Synthetic SQLite lock and replay model only. No production writer, D1 binding, or live migration.',
                    sqlite=sqlite3.sqlite_version,accounts=accounts,titlesPerAccount=titles,sourcesPerTitle=5,
                    seedBytes=seeded,drill=drill,sampledVisiblePeaks=files.peaks,
                    batchesPerDay=0 if small else daily, retainedRowsSensitivity=sizes)

if __name__=='__main__':
    print(json.dumps(main(),indent=2))
