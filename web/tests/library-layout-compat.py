"""Run unchanged production Worker/read/write paths against a scratch layout. Never opens any user DB/migration."""
from pathlib import Path
import tempfile,shutil,subprocess,sys,json,re,argparse,time,os
web=Path(__file__).resolve().parents[1];root=web.parent
p=argparse.ArgumentParser();p.add_argument('--capacity',action='store_true');p.add_argument('--related',choices=['full','media'],default='full');args=p.parse_args();suffix='-media' if args.related=='media' else ''
scripts=['library.integration.mjs','library-races.mjs','library-identity.integration.mjs','library-identity-boundaries.mjs','library-identity-rollout.mjs']
if args.capacity:scripts+=['library-identity-capacity.mjs']
art=(web/'artifacts').resolve();art.mkdir(exist_ok=True);result={}
with tempfile.TemporaryDirectory(prefix='al14-scratch-layout-',dir=art) as t:
 base=Path(t).resolve();assert base.parent==art and base.name.startswith('al14-scratch-layout-')
 sandbox=base/'web';sandbox.mkdir();shutil.copytree(web/'migrations',sandbox/'migrations');shutil.copytree(web/'worker/src',sandbox/'worker/src');shutil.copytree(web/'contracts',sandbox/'contracts')
 (sandbox/'tests').mkdir();shutil.copy2(web/'tests/library-storage.py',sandbox/'tests/library-storage.py')
 docs=base/'docs/client-upgrade/web-sync';docs.mkdir(parents=True);shutil.copy2(root/'docs/client-upgrade/web-sync/capacity-evidence-local.json',docs/'capacity-evidence-local.json')
 mig=sandbox/'migrations/0007_library.sql';s=mig.read_text('utf8');src=(web/'migrations/0007_library.sql').read_bytes()
 # FULL owner+media and page indexes keep their original full-width predicates. Only the compact natural index differs.
 before='CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural);'
 assert s.count(before)==1
 s=s.replace(before,"CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural) WHERE kind='source' OR kind='progress';")
 old='CHECK((deleted=1)=(body IS NULL))) WITHOUT ROWID;';new="CHECK((deleted=1)=(body IS NULL)));"
 assert s.count(old)==1;s=s.replace(old,new)
 s+='\nCREATE TRIGGER scratch_natural_insert BEFORE INSERT ON library_entities WHEN NEW.kind NOT IN (\'source\',\'progress\') AND NEW.natural<>NEW.key BEGIN SELECT RAISE(ABORT,\'natural_key_invariant\'); END;\nCREATE TRIGGER scratch_natural_update BEFORE UPDATE OF key,natural,kind ON library_entities WHEN NEW.kind NOT IN (\'source\',\'progress\') AND NEW.natural<>NEW.key BEGIN SELECT RAISE(ABORT,\'natural_key_invariant\'); END;\n'
 if args.related=='media':
  oldIx='CREATE INDEX library_by_media ON library_entities(user_id,media,kind);';assert s.count(oldIx)==1;s=s.replace(oldIx,'CREATE INDEX library_by_media ON library_entities(media,kind);')
 mig.write_text(s,'utf8')
 for script in scripts:
  start=time.monotonic();log=art/('scratch-layout'+suffix+'-'+script+'.log')
  with log.open('wb')as fd:r=subprocess.run(['node',str(web/'tests'/script)],cwd=sandbox,stdout=fd,stderr=subprocess.STDOUT,timeout=1200)
  result[script]={'exit':r.returncode,'seconds':round(time.monotonic()-start,3),'log':log.name}
  if r.returncode:break
 assert (web/'migrations/0007_library.sql').read_bytes()==src
 cap=sandbox/'artifacts/al14-identity-capacity.json'
 if cap.is_file():shutil.copy2(cap,art/('scratch-layout-capacity'+suffix+'.json'))
 ev=root/'docs/client-upgrade/android-library/al14-evidence'/('scratch-layout-worker'+suffix+'.json')
 ev.write_text(json.dumps({'basis':'local disposable Miniflare/D1 only; default production Worker code and SQL unchanged, test-only schema copy','relatedIndex':args.related,'shape':'full immutable key/account predicate and full page index, rowid, natural partial source/progress plus invariant; never installed to existing CloudTV DB','suites':result},indent=2),'utf8')
 print(result)
 if len(result)!=len(scripts) or any(x['exit'] for x in result.values()):raise SystemExit(1)
