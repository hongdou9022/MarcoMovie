"""Offline, read-only-source demonstration of a candidate fresh-D1 cutover. SQL only, never a deployment.
Only invoked with private TemporaryDirectory paths/connection from library-identity-restore.py."""
from pathlib import Path
from time import monotonic
import sqlite3,hashlib,json
def fresh_candidate(tmp,source,users,anchors):
 assert tmp.name.startswith('cloudtv-al14-offline-') and tmp.is_dir()
 name=Path(source.execute('pragma database_list').fetchone()[2]);assert name.resolve()==(tmp/'restored.sqlite').resolve()
 target=tmp/'fresh-cutover.sqlite';assert not target.exists()
 quoted=lambda s:'"'+s.replace('"','""')+'"'
 def size(c):return c.execute('PRAGMA page_count').fetchone()[0]*c.execute('PRAGMA page_size').fetchone()[0]
 def serial(x):
  if isinstance(x,bytes):return {'sqliteBlob':x.hex()}
  raise TypeError(type(x).__name__)
 def digests(c,names):
  result={}
  for n in names:
   cols=list(c.execute('pragma table_info('+quoted(n)+')'));key=[x[1]for x in sorted((y for y in cols if y[5]),key=lambda v:v[5])];fields=','.join(quoted(x[1]) for x in cols)
   h=hashlib.sha256();count=0
   for row in c.execute('SELECT '+fields+' FROM '+quoted(n)+' ORDER BY '+(','.join(quoted(k)for k in key) or fields)):
    h.update(json.dumps(row,separators=(',',':'),ensure_ascii=False,default=serial).encode());h.update(b'\n');count+=1
   result[n]=(count,h.hexdigest())
  return result
 start=monotonic()
 sch=list(source.execute("SELECT type,name,tbl_name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND sql IS NOT NULL ORDER BY rowid"))
 names=[n for t,n,_,_ in sch if t=='table']
 assert 'library_entities'in names and 'library_state'in names
 pre=digests(source,names);oldbytes=size(source);assert oldbytes<500000000
 c=sqlite3.connect(target,uri=True);c.execute('PRAGMA foreign_keys=OFF')
 # source fixed by caller; URI read-only independent of the new target connection.
 c.execute('ATTACH DATABASE ? AS original',(name.resolve().as_uri()+'?mode=ro',))
 for typ,n,table,sql in sch:
  if typ=='table':
   if n=='library_entities':assert ' WITHOUT ROWID'in sql;sql=sql.replace(' WITHOUT ROWID','',1)
   c.execute(sql)
 # Interrupt a partially copied target BEFORE cutover and roll back. The original is not opened for writing here.
 c.execute('BEGIN IMMEDIATE')
 nonzero=next(n for n in names if pre[n][0]>0 and n!='library_entities')
 c.execute('INSERT INTO '+quoted(nonzero)+' SELECT * FROM original.'+quoted(nonzero));assert c.execute('SELECT count(*) FROM '+quoted(nonzero)).fetchone()[0]>0
 c.rollback();assert c.execute('SELECT count(*) FROM '+quoted(nonzero)).fetchone()[0]==0
 c.execute('BEGIN IMMEDIATE')
 for n in names:
  fields=','.join(quoted(z[1])for z in c.execute('pragma table_info('+quoted(n)+')'))
  c.execute('INSERT INTO '+quoted(n)+'('+fields+') SELECT '+fields+' FROM original.'+quoted(n))
 for typ,n,table,sql in sch:
  if typ in ('index','view'):
   if n=='library_natural':sql="CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural) WHERE kind='source' OR kind='progress'"
   elif n=='library_by_media':sql="CREATE INDEX library_by_media ON library_entities(media,kind)"
   c.execute(sql)
 for typ,n,table,sql in sch:
  if typ=='trigger':c.execute(sql)
 for label,clause in [('insert','BEFORE INSERT'),('update','BEFORE UPDATE OF key,natural,kind')]:
  c.execute("CREATE TRIGGER scratch_natural_"+label+" "+clause+" ON library_entities WHEN NEW.kind NOT IN ('source','progress') AND NEW.natural<>NEW.key BEGIN SELECT RAISE(ABORT,'natural_key_invariant'); END")
 c.commit();c.execute('DETACH DATABASE original');c.execute('PRAGMA foreign_keys=ON')
 assert list(c.execute('PRAGMA foreign_key_check'))==[] and c.execute('PRAGMA quick_check').fetchone()[0]=='ok'
 post=digests(c,names);assert post==pre
 # Rehearse abandoning new target after a real write to fresh DB only, retaining previous DB intact.
 u,m=anchors[0];before=source.execute("SELECT rev,body FROM library_entities WHERE kind='media' AND user_id=? AND key=?",(u,m)).fetchone()
 c.execute("UPDATE library_entities SET rev=rev+1,body=json_set(body,'$.title','isolated-cutover-test') WHERE kind='media' AND user_id=? AND key=?",(u,m));c.commit()
 assert c.execute("SELECT rev FROM library_entities WHERE kind='media' AND user_id=? AND key=?",(u,m)).fetchone()[0]==before[0]+1
 assert source.execute("SELECT rev,body FROM library_entities WHERE kind='media' AND user_id=? AND key=?",(u,m)).fetchone()==before
 assert digests(source,names)==pre
 rows=sum(v[0] for v in pre.values());freshBytes=size(c);c.close()
 return {'basis':'two separate synthetic SQLite files held quiescent, no D1 deployment, no online dual-writer or real rollback','allTables':len(names),'nonemptyTables':sum(v[0]>0 for v in pre.values()),'physicalRowsReconciled':rows,'allTableLogicalDigestsMatched':True,'foreignKeyCheck':True,'quickCheck':True,'failedCopyRolledBackBeforeCutover':True,'oldDatabaseUnchangedAfterCandidateOnlyWrite':True,'oldDatabaseBytes':oldbytes,'newDatabaseBytes':freshBytes,'sumOfTwoLocalDatabasesBytes':oldbytes+freshBytes,'elapsedSeconds':round(monotonic()-start,2),'notProven':['ordinary D1 export/import limits, target binding cutover, live writes and backlog replay, standby switchback after accepting real writes, remote quota/billing/CPU']}
