"""AL14: offline physical backup/restore drill on generated v1 databases only.
No path arguments, no network, no real site reads. Python sqlite3 throughput is not Workers CPU.
"""
import hashlib,json,random,sqlite3,tempfile,shutil,uuid,sys
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
R=random.Random(1467)
def uid():return str(uuid.UUID(int=R.getrandbits(128),version=4))
def enc(o):return json.dumps(o,ensure_ascii=False,separators=(',',':'))
def migration(c,n):c.executescript(next((ROOT/'migrations').glob(f'{n:04}_*.sql')).read_text('utf-8'))
def logical(c):
    h=hashlib.sha256()
    for row in c.execute('SELECT user_id,kind,key,media,natural,rev,at,deleted,body,writer,clear_rev,seen_seq FROM library_entities ORDER BY user_id,kind,key'):
        h.update(enc(row).encode());h.update(b'\n')
    return h.hexdigest()
def counters(c):
    return {'entities':dict(c.execute('SELECT kind,count(*) FROM library_entities GROUP BY kind')), 'rollups':list(c.execute('SELECT sum(favorites),sum(pinned),sum(history),sum(progress) FROM library_state').fetchone())}
def size(c):return c.execute('PRAGMA page_size').fetchone()[0]*c.execute('PRAGMA page_count').fetchone()[0]
with tempfile.TemporaryDirectory(prefix='cloudtv-al14-offline-') as t:
    d=Path(t);assert shutil.disk_usage(d).free>2*1024**3
    db=sqlite3.connect(d/'base.sqlite')
    for n in range(1,8):migration(db,n)
    users=[]; anchors=[]
    for idx in range(10):
        u=uid();users.append(u);db.execute("INSERT INTO users(id,username,role,password_hash,created_at) VALUES(?,?,'vip','local-fixture',0)",(u,u))
        db.execute('INSERT INTO library_state(user_id,revision,favorites,pinned,history,progress) VALUES(?,1,500,10,200,5000)',(u,));rows=[]
        for j in range(5000):
            m=uid();title=f'Fixture {j}';sid=uid();record=lambda k,i,nt,b:(u,k,i,m,nt,1,0,0,enc(b),None)
            rows.append(record('media',m,m,dict(mediaId=m,title=title,year=None,season=1,mediaType='series',externalIds={})))
            if j==0:anchors.append((u,m));alias=uid();rows.append(record('alias',alias,alias,{'mediaId':alias,'targetMediaId':m}))
            if j<500:rows.append(record('favorite',m,m,dict(mediaId=m,addedAt=0,pinnedRank=j+1 if j<10 else None)))
            if j<200:rows.append(record('history',m,m,dict(mediaId=m,editionId='main',episodeId='e1',lineId=None,watchedAt=0,hidden=False)))
            z=uid();rows.append(record('progress',z,enc([m,'main','e1']),dict(progressId=z,mediaId=m,editionId='main',episodeId='e1',positionMs=9000,durationMs=50000,completed=False,playSessionId=sid,sessionSeq=1,intentRevision=1)))
            for l in range(5):
                src=uid();line='fixture-'+str(l);vod='up-'+str(j);rows.append(record('source',src,enc([line,vod,'main']),dict(sourceId=src,mediaId=m,lineId=line,vodId=vod,editionId='main',matchType='confirmed')))
            if len(rows)>700:
                db.executemany('INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer) VALUES(?,?,?,?,?,?,?,?,?,?)',rows);rows.clear()
        if rows:db.executemany('INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer) VALUES(?,?,?,?,?,?,?,?,?,?)',rows)
        db.commit()
    base=dict(digest=logical(db),totals=counters(db),bytes=size(db));backup=sqlite3.connect(d/'v1-backup.sqlite');db.backup(backup);assert logical(backup)==base['digest']
    migration(db,8);assert logical(db)==base['digest'];assert counters(db)==base['totals']
    upgraded=size(db)
    def apply(c):
        for u,m in anchors:
            c.execute('UPDATE library_state SET schema_version=2,revision=2 WHERE user_id=?',(u,))
            c.execute("UPDATE library_entities SET rev=2,body=json_set(body,'$.profile',json(?)) WHERE user_id=? AND kind='media' AND key=?",(enc({'normalizedTitle':'ABC','aliases':['Fixture']}),u,m))
        c.commit()
        return dict(digest=logical(c),totals=counters(c),extensions=c.execute('SELECT sum(identity_bytes) FROM library_state').fetchone()[0],bytes=size(c))
    expected=apply(db)
    restored=sqlite3.connect(d/'restored.sqlite');backup.backup(restored);assert logical(restored)==base['digest'] and counters(restored)==base['totals'];assert 'schema_version' not in [r[1] for r in restored.execute('PRAGMA table_info(library_state)')]
    migration(restored,8);actual=apply(restored);assert actual==expected
    assert expected['totals']['entities']==dict(alias=10,favorite=5000,history=2000,media=50000,progress=50000,source=250000)
    assert 'ok'==restored.execute('PRAGMA quick_check').fetchone()[0]
    out={'method':'local standard SQLite physical backup of synthetic 0007 fixture then 0008 and identical extension replay; NOT actual D1 remote time travel','accounts':10,'distinctTitlesPerAccount':5000,'sourceBindingsPerTitle':5,'v1':base,'v2AfterMigrationBytes':upgraded,'v2Replay':actual,'restoreEquals':True,'extraBytesIfAllReach8MiB':10*8*1024**2-actual['extensions'],'estimated350MBGate':'worst_case_failed' if actual['bytes']+10*8*1024**2-actual['extensions']>350_000_000 else 'within_bound_before_retention','remoteCloudTest':False}
    # Fill legal UTF-8 media extensions uniformly; avoid multiplying logical bytes as a substitute for measured pages.
    names=[str(i)+'A'*180 for i in range(5)];cast=[str(i)+'B'*138 for i in range(5)]
    ext=enc({'aliases':names,'cast':cast});per=len(enc({'profile':json.loads(ext)}).encode())
    for u in users:
        assert per<=2048
        restored.execute("UPDATE library_entities SET body=json_set(body,'$.profile',json(?)) WHERE user_id=? AND kind='media'",(ext,u))
    restored.commit()
    sbytes=size(restored);real=restored.execute('SELECT min(identity_bytes),max(identity_bytes),sum(identity_bytes) FROM library_state').fetchone()
    assert 0<real[1]<=8388608 and real[0]>=0.95*8388608
    out['filled']={'allocatedBytes':sbytes,'minUserExtensionBytes':real[0],'maxUserExtensionBytes':real[1],'totalUserExtensionBytes':real[2],'internalGateBytes':350_000_000,'overInternalGate':sbytes>350_000_000,'upperAccountProjectionMB':500}
    # Physical layout experiments ONLY in this generated copy, not deployable migrations.
    # Repack must retain every entity + all existing entity indexes, quotas and lookup behavior.
    size_before=size(restored);restored.execute('VACUUM');vac=size(restored)
    source=restored; alt=sqlite3.connect(d/'layout-test.sqlite');source.backup(alt)
    table=alt.execute("SELECT sql FROM sqlite_master WHERE type='table' AND name='library_entities'").fetchone()[0]
    objects=[r[0] for r in alt.execute("SELECT sql FROM sqlite_master WHERE tbl_name='library_entities' AND type IN ('index','trigger') AND sql IS NOT NULL")]
    cols='user_id,kind,key,media,natural,rev,at,deleted,body,writer,clear_rev,seen_seq'
    initial=logical(alt);quotaBefore=list(alt.execute('SELECT user_id,identity_bytes FROM library_state ORDER BY user_id'))
    assert 'WITHOUT ROWID' in table
    alt.execute(table.replace('library_entities','scratch_entities',1).replace(' WITHOUT ROWID',''))
    alt.execute(f'INSERT INTO scratch_entities({cols}) SELECT {cols} FROM library_entities ORDER BY user_id,kind,key')
    # Peak is measured on the same SQLite file during the shadow-table copy, before the old table is dropped.
    copy_peak_lower_bound=size(alt)
    for row in list(alt.execute("SELECT name FROM sqlite_master WHERE tbl_name='library_entities' AND type='trigger'")):alt.execute('DROP TRIGGER '+row[0])
    alt.execute('DROP TABLE library_entities');alt.execute('ALTER TABLE scratch_entities RENAME TO library_entities')
    for ddl in objects:alt.execute(ddl)
    alt.commit();alt.execute('VACUUM');assert logical(alt)==initial and quotaBefore==list(alt.execute('SELECT user_id,identity_bytes FROM library_state ORDER BY user_id'))
    alt_size=size(alt);out['layoutOnlyExperiments']={'baselineBytes':size_before,'vacuumedBaselineBytes':vac,'ordinaryRowidSameFieldsAndIndexesBytes':alt_size,'candidateUnder350MB':alt_size<=350000000,'logicalReplayDigestUnchanged':True,'productionMigrationApplied':False}
    # Candidate B: FULL immutable owner/media/page indexes and original hot SQL unchanged.
    # For media/favorite/history/alias the natural key equals the primary key. Use two disjuncts
    # so SQLite can prove the single-kind hot queries imply the partial predicate.
    plain=sqlite3.connect(d/'compatible.sqlite');alt.backup(plain);zero=plain.execute("SELECT COUNT(*) FROM library_entities WHERE kind NOT IN ('source','progress') AND natural<>key").fetchone()[0];assert not zero
    plain.execute('DROP INDEX library_natural');plain.execute("CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural) WHERE kind='source' OR kind='progress'")
    plain.execute("CREATE TRIGGER scratch_natural_insert BEFORE INSERT ON library_entities WHEN NEW.kind NOT IN ('source','progress') AND NEW.natural<>NEW.key BEGIN SELECT RAISE(ABORT,'natural_key_invariant'); END")
    plain.execute("CREATE TRIGGER scratch_natural_update BEFORE UPDATE OF key,natural,kind ON library_entities WHEN NEW.kind NOT IN ('source','progress') AND NEW.natural<>NEW.key BEGIN SELECT RAISE(ABORT,'natural_key_invariant'); END")
    plain.commit();plain.execute('VACUUM');assert logical(plain)==initial
    qps=[]
    for task,params in [("SELECT key FROM library_entities INDEXED BY library_natural WHERE user_id=? AND kind='source' AND natural=?",(users[0],enc(['fixture-0','up-0','main']))),("SELECT key FROM library_entities INDEXED BY library_natural WHERE user_id=? AND kind='progress' AND natural=?",(users[0],enc([anchors[0][1],'main','e1'])))]:
        assert plain.execute(task,params).fetchall()==source.execute(task,params).fetchall()
        assert len(plain.execute(task,params).fetchall())==1;qps.append([list(row)[-1] for row in plain.execute('EXPLAIN QUERY PLAN '+task,params)])
    out['layoutOnlyExperiments']['fullOwnerIndexPrototype']={'bytes':size(plain),'fullLogicalReplayEqual':True,'nonsourceNaturalKeyViolations':zero,'pointReadPlans':qps,'under350MB':size(plain)<=350000000,'oldTablesModified':False}
    # Candidate C retains the FULL media UUID, plus the full account predicate in every lookup.
    # The table primary key, snapshot/paging and natural-key indexes remain fully user-scoped.
    plain.execute("DROP INDEX library_by_media");plain.execute("CREATE INDEX library_by_media ON library_entities(media,kind)")
    plain.commit();plain.execute('VACUUM');csize=size(plain);assert logical(plain)==initial
    shared=uid();plain.execute('SAVEPOINT same_media_fixture')
    for ix,usr in enumerate(users[:2]):
        body=enc(dict(mediaId=shared,title='Same UUID, owner '+str(ix),mediaType='movie',year=None,season=None,externalIds={}))
        plain.execute("INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer) VALUES(?,'media',?,?,?,1,0,0,?,NULL)",(usr,shared,shared,shared,body))
    identicalQuery="SELECT json_extract(body,'$.title') FROM library_entities INDEXED BY library_by_media WHERE user_id=? AND media=? AND kind='media'"
    for ix,usr in enumerate(users[:2]):assert plain.execute(identicalQuery,(usr,shared)).fetchall()==[('Same UUID, owner '+str(ix),)]
    relplan=[row[-1] for row in plain.execute('EXPLAIN QUERY PLAN '+identicalQuery,(users[0],shared))]
    plain.execute('ROLLBACK TO same_media_fixture');plain.execute('RELEASE same_media_fixture');assert logical(plain)==initial
    out['layoutOnlyExperiments']['fullMediaIndexPrototype']={'bytes':csize,'headroom350MB':350000000-csize,'fullLogicalReplayEqual':True,'identicalMediaIdTwoAccountsReturnOnlyRequestedOwner':True,'pointReadPlan':relplan,'unchangedWorkerFullAccountPredicateRequired':True,'under350MB':csize<=350000000,'productionMigrationApplied':False}
    # Occupied physical pages under a bounded rotating event history, with the entire extreme live library still present.
    # This is synthetic SQL, not actual traffic, physical prices or remotely deployed migration time.
    devices={};dayMs=86400000
    for u in users:
        ids=[uid() for _ in range(3)];devices[u]=ids
        for ix,dev in enumerate(ids):plain.execute("INSERT INTO devices(id,user_id,installation,kind,last_seen) VALUES(?,?,?,?,0)",(dev,u,uid(),('android_phone','android_pad','android_tv')[ix]))
    retained=[];seqs={}
    # Choose the 8h short-drama upper sampled event mix, not the lower 4h normal model (280).
    for day in range(1,366):
        now=day*dayMs;batch=[]
        for n in range(1640):
            usr=users[n%10];dev=devices[usr][(n//10+day)%3];seqs[dev]=seqs.get(dev,0)+1
            batch.append((usr,dev,uid(),seqs[dev],hashlib.sha256((dev+':'+str(seqs[dev])).encode()).hexdigest(),day+2,'[]',(day+7)*dayMs))
        plain.executemany("INSERT INTO library_operations(user_id,device_id,batch_id,seq,digest,revision,aliases,expires) VALUES(?,?,?,?,?,?,?,?)",batch)
        for n in range(20):
            ix=n%10;usr,m=anchors[ix];z=uid();nat=enc([m,'main','retired-'+str(day)+'-'+str(n)])
            plain.execute("INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer) VALUES(?,'progress',?,?,?,?,?,1,NULL,NULL)",(usr,z,m,nat,day+2,now))
        # Ideal catch-up cleanup; production's 100-row invocations must run often enough.
        plain.execute("DELETE FROM library_operations WHERE expires<=?",(now,));plain.execute("DELETE FROM library_entities WHERE deleted=1 AND at<=?",((day-90)*dayMs,))
        if day in (7,30,90,365):
            plain.commit();retained.append({'day':day,'bytes':size(plain),'receipts':plain.execute('SELECT count(*) FROM library_operations').fetchone()[0],'tombs':plain.execute('SELECT count(*) FROM library_entities WHERE deleted=1').fetchone()[0]})
    out['layoutOnlyExperiments']['fullMediaIndexPrototype'].update({'sameFileShadowCopyPeakLowerBoundBytes':copy_peak_lower_bound,'retentionRowsActuallyInserted':True,'shortDramaDailyBatches':1640,'dailyTombstoneHypothesis':20,'syntheticDayCheckpoints':retained,'note':'Real physical pages in a synthetic 365-day loop; excludes unrelated legacy metadata growth, real hosting, and transaction/rebuild headroom. Cleanup catches up daily in this fixture.'})
    plain.close()
    if '--fresh-db' in sys.argv:
        from library_fresh_cutover import fresh_candidate
        out['separateDatabaseExperiment']=fresh_candidate(d,source,users,anchors)
    # Filesystem-only prototype. Prefix indexes accelerate; all queries must still filter full immutable IDs.
    alt.execute('DROP INDEX library_by_media');alt.execute("CREATE INDEX library_by_media_compact ON library_entities(substr(media,1,8),kind)")
    alt.execute('DROP INDEX library_page');alt.execute("CREATE INDEX library_page_compact ON library_entities(substr(user_id,1,8),rev,kind,key)")
    alt.execute('DROP INDEX library_natural');alt.execute("CREATE UNIQUE INDEX library_natural_effective ON library_entities(user_id,kind,natural) WHERE kind IN ('source','progress')")
    alt.commit();alt.execute('VACUUM');out['layoutOnlyExperiments']['compactIndexPrototypeBytes']=size(alt)
    # Validate logical equivalence of three candidate hot queries in this disk-only prototype.
    # Neither the shipped Worker nor its migration depends on these prefix indexes.
    probe=[]
    for u,m in anchors:
        page0=source.execute("SELECT kind,key,rev FROM library_entities WHERE user_id=? AND rev>=1 ORDER BY rev,kind,key LIMIT 100",(u,)).fetchall()
        query="SELECT kind,key,rev FROM library_entities INDEXED BY library_page_compact WHERE substr(user_id,1,8)=substr(?,1,8) AND user_id=? AND rev>=1 ORDER BY rev,kind,key LIMIT 100"
        page1=alt.execute(query,(u,u)).fetchall()
        plan=' '.join(str(x) for x in alt.execute('EXPLAIN QUERY PLAN '+query,(u,u)).fetchone())
        assert page0==page1 and len(page1)==100 and 'library_page_compact' in plan
        baseline=source.execute("SELECT kind,key,rev FROM library_entities WHERE user_id=? AND media=? ORDER BY kind,key",(u,m)).fetchall()
        related="SELECT kind,key,rev FROM library_entities INDEXED BY library_by_media_compact WHERE substr(media,1,8)=substr(?,1,8) AND media=? AND user_id=? ORDER BY kind,key"
        assert baseline==alt.execute(related,(m,m,u)).fetchall()
        nat=enc(['fixture-0','up-0','main'])
        first=source.execute("SELECT key FROM library_entities WHERE user_id=? AND kind='source' AND natural=?",(u,nat)).fetchall()
        second=alt.execute("SELECT key FROM library_entities WHERE kind IN ('source','progress') AND user_id=? AND kind='source' AND natural=?",(u,nat)).fetchall()
        assert len(first)==1 and first==second
        probe.append({'pageRows':len(page1),'relatedRows':len(baseline),'naturalRows':len(first)})
    out['layoutOnlyExperiments']['compactHotQueryProbe']={'accounts':len(probe),'rows':probe,'prefixOnlyNeverAuthorizesRows':True,'productionQueryChanged':False,'limitations':'Three read paths on independent scratch files; not all Worker reads/writes, rollout, D1 copying/headroom or billing.'}
    out['layoutOnlyExperiments']['compactIndexVerifiedQueries']=False
    alt.close()
    dst=ROOT/'artifacts'/'al14-identity-restore.json';dst.parent.mkdir(exist_ok=True);dst.write_text(json.dumps(out,indent=2),encoding='utf8');print(json.dumps(out))
    restored.close();backup.close();db.close()
