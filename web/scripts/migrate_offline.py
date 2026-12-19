"""Offline inventory/dry-run/import/reconcile for explicitly supplied read-only SQLite export copies.
No network access. Inputs, DBs and value-bearing reports must stay outside Git. Only print counts.
Never overwrites an existing non-CloudTV DB or takes an action against a production service.
"""
import argparse, base64, hashlib, json, os, re, sqlite3, time, unicodedata
from contextlib import closing
from pathlib import Path
from urllib.parse import urlsplit
from uuid import NAMESPACE_URL,uuid5
BASE=Path(__file__).resolve().parents[1]
TABLES=('user','site','subscription','subscription_site','subscription_source','spider_source','spider_script','setting')
def flag(v):
    if v in (1,True) or isinstance(v,str) and v.strip().lower() in ('1','true','on','yes'):return 1
    if v in (0,False) or isinstance(v,str) and v.strip().lower() in ('0','false','off','no'):return 0
    raise ValueError('ambiguous flag')
def public_url(value):
    u=urlsplit(value or '')
    return u.scheme=='https' and bool(u.hostname) and not (u.username or u.password or u.query or u.fragment) and not any(ord(c)<32 for c in value)
def rows(db,t):
    if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",(t,)).fetchone():return []
    return [dict(r) for r in db.execute('SELECT * FROM "'+t+'"')]
def stable(batch,t,oid):return str(uuid5(NAMESPACE_URL,'cloudtv-offline:'+batch+':'+t+':'+str(oid)))
def fetch(v,*ks,default=None):return next((v[k] for k in ks if k in v),default)
def plan(src,approval,batch):
    users=[];sites=[];report={k:len(rows(src,k)) for k in TABLES};issues={}
    def issue(k):issues[k]=issues.get(k,0)+1
    seen=set()
    for u in rows(src,'user'):
        old=str(u.get('id',''));name=str(fetch(u,'username','name',default='')).strip();role=str(u.get('role',''))
        if not old or not name or name.casefold() in seen:issue('user_identity_conflict');continue
        if old not in approval:issue('user_not_reviewed');continue
        if role not in ('admin','advanced','user'):issue('unmapped_role');continue
        try:enabled=flag(fetch(u,'is_active','enabled','active'))
        except ValueError:issue('unknown_account_status');continue
        hashed=fetch(u,'password_hash','passwordHash',default='')
        if not isinstance(hashed,str) or not re.fullmatch(r'pbkdf2-sha256\$100000\$[a-f0-9]{64}\$[a-f0-9]{64}',hashed):
            issue('password_reset_required');continue # Never accept cleartext or re-enable an unverifiable account.
        seen.add(name.casefold());users.append((stable(batch,'user',old),name,'admin' if role=='admin' else 'vip',enabled,hashed,old))
    keys=set()
    for s in rows(src,'site'):
        old=str(fetch(s,'id','key',default=''));key=str(s.get('key','')).strip();name=str(s.get('name','')).strip();api=s.get('api','')
        try:
            kind=int(s.get('type'));on=flag(fetch(s,'is_active','isActive','enabled'));home=flag(fetch(s,'is_home_search','isHomeSearch',default=0));priority=int(s.get('priority',0))
            if not old or not name or not key or key in keys or kind not in (0,1,4) or not public_url(api):raise ValueError()
            if fetch(s,'custom_proxy','customProxy',default='') or fetch(s,'proxy_mode','proxyMode',default='') not in ('',None,0,'0','none','off','direct'):raise ValueError()
        except (TypeError,ValueError):issue('unpublishable_or_conflicting_site');continue
        keys.add(key);rid=stable(batch,'site',old);raw=s.get('tags') or ''
        try: tags=json.loads(raw) if isinstance(raw,str) and raw.startswith('[') else (raw.split(',') if isinstance(raw,str) else raw)
        except ValueError: tags=[]
        if not isinstance(tags,list) or any(not isinstance(x,str) or len(x)>60 for x in tags):issue('invalid_tags');tags=[]
        sites.append((rid,old,key,dict(name=name,type=kind,api=api,searchable=home),on,priority,tags))
    for name in TABLES[2:]:
        if report[name]:issues['review_'+name]=report[name] # do not mint user subscriptions or publish scripts from legacy tokens
    return users,sites,{'legacy':report,'approved_users':len(users),'eligible_sites':len(sites),'exceptions':issues}
def main():
    ap=argparse.ArgumentParser(description=__doc__);ap.add_argument('mode',choices=['inventory','dry-run','import','verify']);ap.add_argument('source',type=Path);ap.add_argument('--target',type=Path);ap.add_argument('--batch',required=True);ap.add_argument('--approved-users',type=Path);a=ap.parse_args()
    if not re.fullmatch('[A-Za-z0-9_-]{1,64}',a.batch):ap.error('invalid batch ID')
    source=a.source.resolve(strict=True);approval=set()
    if a.approved_users:
        vals=json.loads(a.approved_users.read_text('utf-8-sig'));assert isinstance(vals,list) and all(isinstance(x,(str,int)) for x in vals);approval={str(x) for x in vals}
    with closing(sqlite3.connect(source.as_uri()+'?mode=ro&immutable=1',uri=True)) as src:
        src.row_factory=sqlite3.Row;u,s,stats=plan(src,approval,a.batch)
    if a.mode in ('inventory','dry-run'):print(json.dumps(stats,sort_keys=True));return
    if not a.target or a.target.resolve()==source:ap.error('use a separate local staging target, never the source')
    dest=a.target.resolve()
    if a.mode=='verify' and not dest.is_file():ap.error('verify target missing')
    with closing(sqlite3.connect((dest.as_uri()+'?mode=ro') if a.mode=='verify' else dest,uri=a.mode=='verify')) as db:
        db.execute('PRAGMA foreign_keys=ON')
        if a.mode=='import':
            init=not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' LIMIT 1").fetchone()
            if init:
                for migration in sorted((BASE/'migrations').glob('*.sql')):db.executescript(migration.read_text('utf-8-sig'))
            # Only a dedicated import staging DB: never take over manual-bootstrap or arbitrary DBs.
            if db.execute("SELECT count(*) FROM bootstrap WHERE mode!='import'").fetchone()[0]:raise SystemExit('refusing manually bootstrapped database')
            if not any(x[2]=='admin' and x[3] for x in u):raise SystemExit('at least one reviewed, enabled, verifiable admin is required')
            db.execute('BEGIN IMMEDIATE');db.execute("INSERT OR IGNORE INTO bootstrap VALUES(1,'import')")
            db.execute('CREATE TABLE IF NOT EXISTS legacy_import(batch TEXT,kind TEXT,old_id TEXT,new_id TEXT,PRIMARY KEY(batch,kind,old_id),UNIQUE(kind,old_id))')
            now=int(time.time()*1000)
            for uid,name,role,on,pwd,old in u:
                if db.execute("SELECT 1 FROM legacy_import WHERE batch=? AND kind='user' AND old_id=?",(a.batch,old)).fetchone():continue
                db.execute('INSERT INTO users(id,username,role,enabled,password_hash,created_at) VALUES(?,?,?,?,?,?)',(uid,name,role,on,pwd,now));db.execute('INSERT INTO legacy_import VALUES(?,?,?,?)',(a.batch,'user',old,uid))
            for rid,old,key,payload,on,priority,tags in s:
                if db.execute("SELECT 1 FROM legacy_import WHERE batch=? AND kind='site' AND old_id=?",(a.batch,old)).fetchone():continue
                db.execute("INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES(?,'sites',?,?,?,?,?)",(rid,key,payload['name'],json.dumps(payload,ensure_ascii=False),on,priority))
                db.execute('INSERT INTO site_configs VALUES(?,?)',(rid,json.dumps({'legacyKey':key,'isHomeSearch':bool(payload['searchable']),'legacyProxy':'not_carried'})))
                for label in sorted(set(t.strip() for t in tags if t.strip())):
                    norm=unicodedata.normalize('NFKC',label).casefold();tid=stable(a.batch,'tag',norm);db.execute('INSERT OR IGNORE INTO tags VALUES(?,?,?)',(tid,label,norm))
                    db.execute('INSERT OR IGNORE INTO line_tags SELECT ?,id FROM tags WHERE normalized=?',(rid,norm))
                db.execute('INSERT INTO legacy_import VALUES(?,?,?,?)',(a.batch,'site',old,rid))
            db.commit()
        expected={'user':len(u),'site':len(s)};actual=dict(db.execute('SELECT kind,count(*) FROM legacy_import WHERE batch=? GROUP BY kind',(a.batch,)))
        if any(actual.get(k,0)!=n for k,n in expected.items()) or list(db.execute('PRAGMA foreign_key_check')):raise SystemExit('reconciliation mismatch')
    print(json.dumps({**stats,'verified':expected},sort_keys=True))
if __name__=='__main__':main()
