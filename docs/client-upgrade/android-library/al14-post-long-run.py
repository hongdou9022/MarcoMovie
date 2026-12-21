"""Guarded local device sequence; never interrupts a live long run or touches an unrecognized install.
Expects existing QA APKs and AL14_SYNTHETIC_PASSWORD from the private local harness. No production calls."""
import argparse,json,os,sys,subprocess,threading,time
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
p=argparse.ArgumentParser();p.add_argument('--run',choices=['r1','r2','r3'],required=True);p.add_argument('--wait-minutes',type=int,default=0);args=p.parse_args()
assert 0<=args.wait_minutes<=65
here=Path(__file__).resolve().parent;root=here.parents[2];os.chdir(root)
ev=here/'al14-evidence';lab=root/'build/al14-lab';target=ev/('post-long-'+args.run+'.json');assert not target.exists(),'Keep the previous report; use a new run label'
assert os.environ.get('AL14_SYNTHETIC_PASSWORD') and (ev/'build-retest.json').is_file()
installationLock=threading.Lock();fileLock=threading.Lock();out={};serials={'mobile':'127.0.0.1:16384','tv':'emulator-5580'};adb=str(Path(os.environ['ANDROID_HOME'])/'platform-tools/adb.exe')
def record():
 with fileLock:
  tmp=target.with_suffix('.tmp');tmp.write_text(json.dumps(out,indent=2),'utf8');tmp.replace(target)
def call(kind,name,cmd,timeout,env=None):
 log=lab/('postlong-'+args.run+'-'+kind+'-'+name+'.log')
 with log.open('wb')as f:q=subprocess.run(cmd,cwd=root,env=env,stdout=f,stderr=subprocess.STDOUT,timeout=timeout)
 if q.returncode:raise RuntimeError(name+' returned '+str(q.returncode))
def rpc(kind,*flags):
 return subprocess.check_output([adb,'-s',serials[kind],*flags],text=True,timeout=20,stderr=subprocess.DEVNULL)
def enter(kind):
 state={'status':'awaiting existing playback evidence','physical':False};out[kind]=state;record();path=ev/('frames-final-'+kind+'-r1.json');limit=time.monotonic()+args.wait_minutes*60
 try:
  while True:
   try:q=json.loads(path.read_text('utf8'));rows=q['samples']
   except (FileNotFoundError,json.JSONDecodeError,KeyError):rows=[]
   if rows and (len(rows)>=61 or any('error' in r or not r.get('audio') or r.get('pixelDelta',0)<=0 or not r.get('samePid') for r in rows)):break
   if time.monotonic()>=limit:raise RuntimeError('Prior P01 still active/incomplete; no device touched')
   time.sleep(8)
  state.update(priorSamples=len(rows),priorComplete=len(rows)==61 and all(r.get('audio') and r.get('samePid') and r.get('pixelDelta',0)>0 for r in rows));record()
  deep,media,old=(18980,18981,18960) if kind=='mobile' else (18982,18983,18950)
  import urllib.request
  for port in [media]:
   with urllib.request.urlopen(f'http://127.0.0.1:{port}/qa/control',timeout=4)as q:assert json.load(q)['scenario']=='normal'
  # Only repoint the test-created reverse rule; do not remove other user mappings.
  rev=rpc(kind,'reverse','--list').splitlines()
  assert any(x.split()[-2:]==['tcp:18940','tcp:'+str(old)] for x in rev),'Unexpected QA API reverse; no device touched'
  assert not any(x.split()[-2]==f'tcp:{media}' and x.split()[-1]!=f'tcp:{media}' for x in rev if len(x.split())>=2)
  with installationLock:
   call(kind,'install',[sys.executable,'-X','utf8',str(here/'al14-verify-install.py'),'--replace-owned','--prior','l2','--phase','final','--kind',kind],180)
   installed=json.loads((ev/'device-installs-final.json').read_text('utf8'))[kind];actual=json.loads((ev/'build-retest.json').read_text('utf8'))[kind]['sha256'];assert installed['releaseSha256']==actual
  state.update(status='isolated latest candidate installed',confirmedPayloadFiles=installed['verifiedPayloads'],sha256=actual);record()
  rpc(kind,'reverse','tcp:18940',f'tcp:{deep}');rpc(kind,'reverse',f'tcp:{media}',f'tcp:{media}')
  call(kind,'local-login',[sys.executable,'-X','utf8',str(here/'al14-device-native.py'),kind,'login','--run',args.run],150)
  env=dict(os.environ);env.pop('AL14_SYNTHETIC_PASSWORD',None);env['AL14_DEEP_FAULTS']='1'
  call(kind,'fault-cases',[sys.executable,'-X','utf8',str(here/'al14-native-faults.py'),kind,'P03','P04','P05','P06','P07','P11','P12','P13','P16','P22','--run',args.run],2100,env)
  faults=json.loads((ev/f'faults-{kind}-{args.run}.json').read_text('utf8'))['rows'];state.update(status='fault observations recorded individually, not an automatic acceptance',outcomes={x['case']:x['status'] for x in faults})
 except Exception as ex:
  state['status']='blocked';state['reason']=str(ex)[:180] if isinstance(ex,(RuntimeError,AssertionError)) else type(ex).__name__
 finally:record()
with ThreadPoolExecutor(max_workers=2)as ex:list(ex.map(enter,serials))
print({k:v['status'] for k,v in out.items()})
if any(v['status']=='blocked' for v in out.values()):raise SystemExit(1)
