"""After both owning device workflows have ended, run a new 60-minute P01 on genuinely latest packages."""
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from urllib import request
import json,os,socket,sys,time,subprocess,threading,argparse
p=argparse.ArgumentParser();p.add_argument('--wait-minutes',type=int,default=0);p.add_argument('--candidate',choices=['settings','terminal'],default='settings');p.add_argument('--retry-mobile',action='store_true');args=p.parse_args();assert 0<=args.wait_minutes<=110
here=Path(__file__).resolve().parent;root=here.parents[2];ev=here/'al14-evidence';lab=root/'build/al14-lab';finalEdge=args.candidate=='terminal';run='r3' if finalEdge else 'r2';target=ev/('latest-endurance-terminal.json' if finalEdge else 'latest-endurance.json');parentTarget=target
if args.retry_mobile:
 assert finalEdge and json.loads(parentTarget.read_text('utf8'))['devices']['mobile']['status']=='not passed'
 assert not (ev/'frames-final-mobile-r3.json').exists()
 target=ev/'latest-endurance-terminal-mobile-retry.json'
assert not target.exists()
assert os.environ.get('AL14_SYNTHETIC_PASSWORD')
lock=threading.Lock();inst=threading.Lock();results={'basis':'existing test devices, fresh disposable device-specific sources, formal code equal to isolated DEX/SO; not physical or production provider','devices':{}}
def save():
 with lock:
  t=target.with_suffix('.tmp');t.write_text(json.dumps(results,indent=2),'utf8');t.replace(target)
def read(p):
 try:return json.loads(p.read_text('utf8'))
 except (OSError,ValueError):return {}
def verifyEnd():
 j=read(ev/'joint-device-r1.json');s=read(ev/'post-long-r1.json')
 return j.get('stages',{}).get('closed') and all(s.get(k,{}).get('status','').startswith('fault observations recorded') or s.get(k,{}).get('status')=='blocked' for k in ['mobile','tv'])
save();t=time.monotonic()+60*args.wait_minutes
while not verifyEnd():
 if time.monotonic()>=t:results['blocker']='earlier device test still active; no device touched';save();raise SystemExit(1)
 time.sleep(10)
def serve(kind):
 state={'status':'starting clean owned fixture'};results['devices'][kind]=state;save()
 proc=None;fout=ferr=None
 try:
  from shutil import which
  ser,port,media,deep={'mobile':('127.0.0.1:16384',19000,19001,18980),'tv':('emulator-5580',19002,19003,18982)}[kind]
  latest=read(ev/('build-terminal.json' if finalEdge else 'build-retest.json'))[kind]['sha256'];before=read(ev/'build-retest.json')[kind]['sha256'];prior='joint' if kind in read(ev/'device-installs-joint.json') else 'final'
  if args.retry_mobile:prior='terminal';before=latest
  ownership=read(ev/('device-installs-'+prior+'.json')).get(kind);assert ownership and ownership['releaseSha256']==before,'Install record does not match newest original'
  adb=str(Path(os.environ['ANDROID_HOME'])/'platform-tools/adb.exe')
  def ad(*flags):return subprocess.check_output([adb,'-s',ser,*flags],timeout=30,stderr=subprocess.DEVNULL).decode('utf8','replace')
  rev=[line.split()[-2:] for line in ad('reverse','--list').splitlines()]
  assert ['tcp:18940','tcp:'+str(port if args.retry_mobile else 18970 if prior=='joint' else deep)] in rev,'Unexpected input owner on device, no takeover'
  for pp in (port,media):
   with socket.socket() as sk:sk.settimeout(1);assert sk.connect_ex(('127.0.0.1',pp))!=0,'Test port busy'
  cmd=[which('node'),str(root/'web/tests/al14-device-host.mjs')];assert cmd[0]
  env=dict(os.environ);env.update(TEST_PORT=str(port),TEST_MEDIA_PORT=str(media),AL14_PIPE_OWNER='1');env.pop('AL14_MULTI_SITE',None)
  if args.retry_mobile:
   for p0 in [lab/f'endurance-{kind}{tail}' for tail in ('.out','.err','-login.log','-play.log','-install.log')]+[ev/(kind+'-native-'+act+'-P01-r3.json')for act in ('login','play')]:
    if p0.is_file():
     from shutil import copyfile
     dest=p0.with_name(p0.stem+'-attempt1'+p0.suffix);assert not dest.exists();copyfile(p0,dest)
  fout=(lab/f'endurance-{kind}.out').open('wb');ferr=(lab/f'endurance-{kind}.err').open('wb')
  proc=subprocess.Popen(cmd,cwd=root,env=env,stdin=subprocess.PIPE,stdout=fout,stderr=ferr,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
  for _ in range(25):
   if proc.poll() is not None:raise RuntimeError('private fixture terminated')
   try:
    with request.urlopen(f'http://127.0.0.1:{media}/qa/library',timeout=1.5)as r:val=json.load(r)
    if val.get('origin')=='isolated fixture only' and not val.get('entities'):break
   except Exception:pass
   time.sleep(.6)
  else:raise RuntimeError('private fixture not ready')
  def helper(tag,name,extra,tm):
   with (lab/f'endurance-{kind}-{tag}.log').open('wb')as log:r=subprocess.run([sys.executable,'-X','utf8',str(here/name),*extra],cwd=root,stdout=log,stderr=subprocess.STDOUT,timeout=tm)
   if r.returncode:raise RuntimeError(tag+' failed; partial evidence retained')
  with inst:helper('install','al14-verify-install.py',['--replace-owned','--prior',prior,'--phase','terminal-retry' if args.retry_mobile else 'terminal' if finalEdge else 'endurance','--kind',kind],180)
  proof=read(ev/('device-installs-terminal-retry.json' if args.retry_mobile else 'device-installs-terminal.json' if finalEdge else 'device-installs-endurance.json'))[kind];assert proof['releaseSha256']==latest,'Installed original differs from required signed build'
  ad('reverse','tcp:18940','tcp:'+str(port));ad('reverse','tcp:'+str(media),'tcp:'+str(media))
  helper('login','al14-device-native.py',[kind,'login','--run','P01-'+run],180);helper('play','al14-device-native.py',[kind,'play','--run','P01-'+run],150)
  state.update(status='native 60-minute measurement underway',originalSha256=latest);save()
  helper('sample','al14-frames.py',[kind,'--label','final','--run',run,'--minutes','60','--origin','endurance'],3800)
  data=read(ev/f'frames-final-{kind}-{run}.json');rows=data['samples'];first=data['initial'];last=rows[-1]['serviceSharedCounts'];assert len(rows)==61 and all(z['samePid'] and z['audio'] and z['resumed'] and z['pixelDelta']>0 for z in rows)
  mediaExtra=sum(last['media'].get(f'backup{i}.bytes',0)-first['media'].get(f'backup{i}.bytes',0) for i in range(1,4))
  state.update(status='complete native interval',minuteSamples=len(rows),progressSubmittedDelta=last['progressSubmitted']-first['progressSubmitted'],extraBackupBytes=mediaExtra,workerDelta={k:v-first['workerRoutes'].get(k,0) for k,v in last['workerRoutes'].items() if v!=first['workerRoutes'].get(k,0)})
  if finalEdge:
   save()
   begin=time.monotonic();tailEvents=[]
   def observed():
    if fout:fout.flush()
    facts=[]
    for raw in (lab/f'endurance-{kind}.out').read_text('utf8',errors='replace').splitlines():
     if not raw.startswith('EVENT '):continue
     try:record=json.loads(raw[6:])
     except ValueError:continue
     for op in record.get('ops',[]):
      if isinstance(op,list)and len(op)==3 and op[0]in ['progress.complete','history.update','progress.update'] and op[1]in ['ep-1','ep-2']:facts.append({'t':record.get('t'),'op':op[0],'episode':op[1],'positionMs':op[2]})
    return facts
   while time.monotonic()-begin<540:
    tailEvents=observed()
    if any(e['episode']=='ep-2' and e['op']=='progress.update' and (e['positionMs']or 0)>0 for e in tailEvents):break
    time.sleep(5)
   cs=sum(e['episode']=='ep-1' and e['op']=='progress.complete' for e in tailEvents);nextPlayed=any(e['episode']=='ep-2' and e['op']=='progress.update' and (e['positionMs']or 0)>0 for e in tailEvents)
   state['naturalEnd']={'terminalSubmissions':cs,'nextEpisodeActualPositive':nextPlayed,'passed':cs==1 and nextPlayed,'observed':tailEvents,'secondsAfterLongSample':round(time.monotonic()-begin,2)}
 except Exception as ex:state.update(status='not passed',reason=str(ex)[:150] if isinstance(ex,(RuntimeError,AssertionError))else type(ex).__name__)
 finally:
  save()
  if proc is not None and proc.poll() is None:
   try:
    proc.stdin.close();proc.wait(timeout=15)
   except (OSError,subprocess.TimeoutExpired):
    if proc.poll() is None:proc.terminate()
  if fout:fout.close()
  if ferr:ferr.close()
with ThreadPoolExecutor(max_workers=2)as pool:list(pool.map(serve,['mobile'] if args.retry_mobile else ['mobile','tv']))
print({k:z['status']for k,z in results['devices'].items()})
if not all(z.get('status')=='complete native interval' for z in results['devices'].values()):raise SystemExit(1)
