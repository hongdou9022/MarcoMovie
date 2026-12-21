"""Isolated regression probe. Does not report a case pass unless media origin and actual decoder agree."""
import argparse,json,sys,subprocess,re,os,time,urllib.request,io,collections
from pathlib import Path
from PIL import Image,ImageChops,ImageStat
p=argparse.ArgumentParser();p.add_argument('kind',choices=['mobile','tv']);p.add_argument('ids',nargs='+',choices=['P03','P04','P05','P06','P07','P08','P11','P12','P13','P16','P22']);p.add_argument('--run',choices=['r1','r2','r3'],required=True);a=p.parse_args()
root=Path(__file__).resolve().parents[3];base=root/'docs/client-upgrade/android-library';adb=Path(os.environ['ANDROID_HOME'])/'platform-tools/adb.exe';pkg='local.al14.'+a.kind
dev,port,log={'tv':('emulator-5580',18951,'long-server.out'),'mobile':('127.0.0.1:16384',18961,'mobile-server.out')}[a.kind]
advanced=os.environ.get('AL14_DEEP_FAULTS')=='1'
if advanced:port,log={'tv':(18983,'deep-tv.out'),'mobile':(18981,'deep-mobile.out')}[a.kind]
url=f'http://127.0.0.1:{port}/qa/control'
rules={'P03':'missing','P04':'gone','P05':'delay3','P06':'delay10','P07':'intermittent','P08':'offline','P11':'decode','P12':'allMissing','P13':'unmatchable','P16':'selfHeal','P22':'limited'}
if advanced:rules.update({'P04':'retryOnce','P05':'stream3','P06':'stream10','P07':'streamRepeat'})
if not advanced and any(x in ('P12','P13','P16') for x in a.ids):raise SystemExit('These cases require the extended isolated origin')
def request(mode=None):
 req=urllib.request.Request(url+('?mode='+mode if mode else ''),method='POST' if mode else 'GET')
 with urllib.request.urlopen(req,timeout=5) as r:return None if mode else json.load(r)
def adbOut(*args):return subprocess.check_output([str(adb),'-s',dev,*args],timeout=15,stderr=subprocess.DEVNULL)
def sh(*args):return adbOut('shell',*args).decode('utf8','replace').strip()
def video():
 im=Image.open(io.BytesIO(adbOut('exec-out','screencap','-p'))).convert('RGB');w,h=im.size;return im.crop((w//5,h//6,w*4//5,h*2//5 if a.kind=='mobile' and h>w else h*4//5)).resize((128,64))
def libraryEvents():
 text=(root/'build/al14-lab'/log).read_text('utf8',errors='replace');return collections.Counter(o[0] for line in text.splitlines() if line.startswith('EVENT ') for o in json.loads(line[6:])['ops'] if o and isinstance(o[0],str))
def memory():
 try:
  data=sh('dumpsys','meminfo',pkg);hit=re.search(r'TOTAL PSS:\s*([0-9,]+)',data);return int(hit.group(1).replace(',','')) if hit else None
 except Exception:return None
def checkpoint():
 if not advanced:return None
 try:
  with urllib.request.urlopen(f'http://127.0.0.1:{port}/qa/library',timeout=5)as r:val=json.load(r)
  return {'rev':(val.get('state') or {}).get('revision'),'rows':[{k:v for k,v in x.items() if k in ('kind','media','episode','edition','source','position','duration','rev','status')} for x in val.get('entities',[]) if x.get('kind') in ('history','progress','source')]}
 except Exception:return None
def timeLabels():
 try:
  from xml.etree import ElementTree as T
  b=adbOut('exec-out','uiautomator','dump','/dev/tty');tree=T.fromstring(b[b.index(b'<?xml'):b.rindex(b'</hierarchy>')+12])
  return sorted(set(z for n in tree.iter('node') if n.get('package')==pkg for z in [n.get('text') or n.get('content-desc') or ''] if re.fullmatch(r'\s*\d{1,2}:\d{2}(?::\d{2})?(?:\s*/\s*\d{1,2}:\d{2}(?::\d{2})?)?\s*',z)))
 except Exception:return []
def sample():
 pid=sh('pidof',pkg);active=sh('dumpsys','activity','activities')
 top=bool(pid) and any(pkg in line and any(s in line for s in ('ResumedActivity:','topResumedActivity','mResumedActivity')) for line in active.splitlines())
 if not top:return {'top':False,'alive':bool(pid),'moving':False,'audio':False}
 sound=sh('dumpsys','audio');audio=any('/'+pid+' ' in line and 'state:started' in line for line in sound.splitlines())
 if not audio:return {'top':True,'alive':True,'moving':False,'audio':False}
 one=video();time.sleep(.65);d=sum(ImageStat.Stat(ImageChops.difference(one,video())).mean)/3
 return {'top':True,'alive':True,'moving':d>0,'audio':True,'delta':round(d,4)}
evidence=base/'al14-evidence';outfile=evidence/('faults-'+a.kind+'-'+a.run+'.json');rows=json.loads(outfile.read_text('utf8'))['rows'] if outfile.exists() else []
if any(z.get('case') in a.ids for z in rows):raise SystemExit('Refusing to overwrite an observed case')
def save():outfile.write_text(json.dumps({'basis':'owned synthetic local origin; distinct device; no private source/plugin','rows':rows},indent=2),'utf8')
assert ('package:'+pkg) in sh('pm','list','packages',pkg).splitlines()
assert request().get('scenario')=='normal','Busy control origin; do not change another running test'
def workerRoutes():
 route=collections.Counter()
 for l in (root/'build/al14-lab'/log).read_text('utf8',errors='replace').splitlines():
  m=re.match(r'^(GET|POST) (/api/v2/[a-zA-Z0-9/_-]+) ([1-5][0-9][0-9])$',l)
  if m:route[m[1]+' '+m[2]+' '+m[3]]+=1
 return route
# A genuine uninterrupted native playback window BEFORE applying any error. An app timestamp, build or
# source response by itself cannot establish the redundant settings-GET was removed.
if advanced and not rows:
 fn=evidence/('postfix-stable-'+a.kind+'-'+a.run+'.json')
 if not fn.exists():
  h={'basis':'three-minute stable newest installed isolated package, spare traffic versus baseline; not 60-minute gate','samples':[]}
  try:
   sh('am','force-stop',pkg);sh('am','start','-n',pkg+'/com.pilipala.marcomovie.MainActivity');time.sleep(2)
   code=subprocess.run([sys.executable,'-X','utf8',str(base/'al14-device-native.py'),a.kind,'play','--run','P01-'+a.run],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=85).returncode
   if code!=0:raise RuntimeError('No native playback from owned origin')
   h['initialCloud']=checkpoint();initial=workerRoutes();start=time.monotonic()
   for idx in range(4):
    time.sleep(max(0,start+60*idx-time.monotonic()));h['samples'].append(dict(**sample(),elapsedS=round(time.monotonic()-start,2),pssKiB=memory()))
    if not h['samples'][-1].get('moving'):break
   h['workerRequests']=dict(workerRoutes()-initial);h['finalCloud']=checkpoint()
   h['stableFullWindow']=len(h['samples'])==4 and all(v.get('moving') and v.get('audio') for v in h['samples'])
   h['settingsGets']=sum(v for k,v in h['workerRequests'].items()if k.startswith('GET /api/v2/me/settings/'))
  except Exception as e:h['blocked']=str(e)[:90] if isinstance(e,RuntimeError)else type(e).__name__
  fn.write_text(json.dumps(h,indent=2),'utf8')
for c in a.ids:
 mode=rules[c];out={'case':c,'mode':mode,'status':'NOT VERIFIED','samples':[],'realProvider':False};rows.append(out);before=request()['counters'];beforeOps=libraryEvents();started=time.monotonic()
 try:
  # Stop ONLY this known QA app. Never clear storage, stop the emulator, or touch a personal package.
  sh('am','force-stop',pkg);request(mode);sh('am','start','-n',pkg+'/com.pilipala.marcomovie.MainActivity');time.sleep(2.5)
  helper=subprocess.run([sys.executable,'-X','utf8',str(base/'al14-device-native.py'),a.kind,'play','--run',c+'-'+a.run],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=70)
  out['initialNativeNavigationExit']=helper.returncode;out['pssKiBAfterNavigation']=memory();out['cloudAfterNavigation']=checkpoint()
  for i in range(24 if advanced else 12):
   f=sample();f['elapsedS']=round(time.monotonic()-started,2);out['samples'].append(f)
   current=request()['counters'];backups=sum(current.get('backup'+str(z)+'.requests',0)-before.get('backup'+str(z)+'.requests',0) for z in [1,2,3])
   if i>=1 and (backups or c=='P05' and (not advanced or current.get('sample.injectedGaps',0)>before.get('sample.injectedGaps',0) and time.monotonic()-started>25)) and all(s['audio'] and s['moving'] for s in out['samples'][-2:]):break
   time.sleep(1.5)
  delta={k:v-before.get(k,0) for k,v in request()['counters'].items() if v-before.get(k,0)!=0};out['originDelta']=delta
  out['pssKiBAtLastSample']=memory();out['cloudAtEnd']=checkpoint();out['visibleTimeLabelsOnly']=timeLabels() if out['samples'] and out['samples'][-1].get('top') else []
  out['libraryOpDelta']=dict(libraryEvents()-beforeOps);stable=len(out['samples'])>=2 and all(z['moving'] and z['audio'] for z in out['samples'][-2:])
  backups=sum(delta.get('backup'+str(n)+'.requests',0) for n in [1,2,3]);attempts=delta.get('sample.requests',0)
  if c in ('P03','P04','P11') and stable and backups and attempts:out['status']='RECOVERY_OBSERVED';out['remaining']='cooldown/refresh policy, actual resume position and cross-device writer require separate checks'
  elif c=='P05' and attempts and stable and not backups and (not advanced or delta.get('sample.injectedGaps',0)>0):out['status']='SHORT_DELAY_RECOVERED';out['remaining']='elapsed UI navigation not decision-to-first-frame'
  elif c=='P06' and attempts and stable:out['status']='OUTCOME_OBSERVED';out['remaining']='stream gap is measured at the origin, not the decoder; verify wait threshold and bounded switch at the player' if advanced else 'this delays the first HTTP headers; not 8 seconds of post-first-frame buffering'
  else:out['remaining']='source-side injection is not sufficient to accept all P case assertions; see counters'
 except Exception as e:out['error']=type(e).__name__;out['cloudAtEnd']=checkpoint()
 finally:
  try:
   end=request()['counters'];out.setdefault('originDelta',{k:v-before.get(k,0) for k,v in end.items() if v!=before.get(k,0)})
   out.setdefault('libraryOpDelta',dict(libraryEvents()-beforeOps));out['totalSeconds']=round(time.monotonic()-started,3)
  finally:request('normal');save()
# Device actions run only on the SHA-guarded current package. They change no system networking,
# display preferences or personal application data. Keep negative observations as negative.
if advanced and len(a.ids)>=8:
 extraFile=evidence/('player-actions-'+a.kind+'-'+a.run+'.json');assert not extraFile.exists()
 actions={};summary={'basis':'native QA playback against own direct source; not physical hardware','cases':actions}
 def writeExtra():extraFile.write_text(json.dumps(summary,indent=2,ensure_ascii=False),'utf8')
 def ui():
  from xml.etree import ElementTree as XML
  if not any(pkg in z and ('topResumedActivity' in z or 'mResumedActivity' in z or 'ResumedActivity:' in z)for z in sh('dumpsys','activity','activities').splitlines()):return []
  b=adbOut('exec-out','uiautomator','dump','/dev/tty')
  return [n for n in XML.fromstring(b[b.index(b'<?xml'):b.rindex(b'</hierarchy>')+12]).iter('node')if n.get('package')==pkg]
 def textOf(n):return (n.get('content-desc') or n.get('text') or '').strip()
 def point(n):
  x,y,X,Y=map(int,re.findall(r'-?\d+',n.get('bounds')));return (x+X)//2,(y+Y)//2
 def press(opts):
  ns=ui()
  candidate=next((n for t in opts for n in ns if textOf(n)==t),None)
  if candidate is None:return False
  if a.kind=='mobile':sh('input','tap',*map(str,point(candidate)));time.sleep(.8);return True
  seen=set()
  for _ in range(18):
   ns=ui();cur=next((n for n in ns if n.get('focused')=='true'),None);candidate=next((n for t in opts for n in ns if textOf(n)==t),None)
   if cur is None or candidate is None:return False
   if cur.get('bounds')==candidate.get('bounds') or textOf(cur) in opts:sh('input','keyevent','23');time.sleep(.7);return True
   x,y=point(cur);X,Y=point(candidate);d=('22' if X>x else '21')if abs(X-x)>=abs(Y-y)else('20' if Y>y else '19')
   key=(x,y,d)
   if key in seen:return False
   seen.add(key);sh('input','keyevent',d);time.sleep(.18)
  return False
 def clocks():return {str((x.get('media'),x.get('episode'),x.get('edition'))):x.get('position') for x in (checkpoint() or {}).get('rows',[]) if x.get('kind')=='progress'}
 def prep():
  sh('am','force-stop',pkg);sh('am','start','-n',pkg+'/com.pilipala.marcomovie.MainActivity');time.sleep(2)
  x=subprocess.run([sys.executable,'-X','utf8',str(base/'al14-device-native.py'),a.kind,'play','--run','P09-'+a.run],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=85)
  if x.returncode or not sample().get('moving'):raise RuntimeError('Native moving clip not available')
 def reveal():
  ns=ui()
  if not ns:return False
  if a.kind=='tv':sh('input','keyevent','82');time.sleep(.4);return True
  vid=next((n for n in ns if n.get('class','').endswith(('SurfaceView','TextureView'))),None)
  if vid is None:return False
  sh('input','tap',*map(str,point(vid)));time.sleep(.3);return True
 try:
  prep();x=actions['P09']={'status':'NOT VERIFIED','samples':[]}
  paused=press(['播放或暂停','暂停','正在播放，确认暂停'])
  if not paused:reveal();paused=press(['播放或暂停','暂停','正在播放，确认暂停'])
  time.sleep(2);obs=sample()
  if paused and obs.get('top') and not obs.get('audio'):
   time.sleep(3);before=libraryEvents();original=clocks();c0=request()['counters'];start=time.monotonic()
   for mark in (0,120,300,600):
    time.sleep(max(0,start+mark-time.monotonic()));v=sample();x['samples'].append({'seconds':round(time.monotonic()-start,2),**v});writeExtra()
    if not v.get('top') or v.get('audio'):break
   x['cloudPositionsUnchanged']=original==clocks();x['eventsWhilePaused']=dict(libraryEvents()-before);x['extraBackupRequests']=sum(request()['counters'].get('backup'+str(i)+'.requests',0)-c0.get('backup'+str(i)+'.requests',0)for i in (1,2,3))
   x['status']='OBSERVED_PAUSED_10M' if len(x['samples'])==4 and x['samples'][-1]['seconds']>=600 and x['cloudPositionsUnchanged'] and not x['eventsWhilePaused'] and x['extraBackupRequests']==0 and all(z.get('top') and not z.get('audio') for z in x['samples'])else 'NOT VERIFIED'
   if not press(['继续播放','已暂停，确认继续','播放或暂停','播放']):reveal();press(['继续播放','已暂停，确认继续','播放或暂停','播放'])
   x['afterResume']=sample()
  else:x['reason']='Could not establish in-app pause while same package remained foreground; did not send system-wide media keys'
  writeExtra()
  a10=actions['P10']={'status':'NOT VERIFIED'}
  if not sample().get('moving'):prep()
  ns=ui();bar=next((n for n in ns if n.get('class','').endswith('SeekBar')),None)
  if bar is None:reveal();bar=next((n for n in ui() if n.get('class','').endswith('SeekBar')),None)
  if bar is not None and a.kind=='mobile':
   X,Y,Z,W=map(int,re.findall(r'-?\d+',bar.get('bounds')));y=(Y+W)//2
   a10['beforeCloud']=clocks()
   for pos in [.28,.5,.1]:sh('input','tap',str(int(X+(Z-X)*pos)),str(y));time.sleep(.3)
   time.sleep(5);a10['afterCloud']=clocks();a10['afterFrame']=sample();a10['status']='NATIVE_SCRUB_OBSERVED' if a10['afterFrame'].get('moving') and a10['beforeCloud']!=a10['afterCloud'] else 'NOT VERIFIED'
  elif a.kind=='tv':
   a10['note']='A touch seek on TV is not accepted as a remote seek';a10['beforeCloud']=clocks()
   if any(n.get('focused')=='true' and n.get('class','').endswith('SeekBar') for n in ns):
    for arrow in ('22','22','21'):sh('input','keyevent',arrow);time.sleep(.3)
    time.sleep(4);a10['afterCloud']=clocks();a10['afterFrame']=sample()
    if a10['afterCloud']!=a10['beforeCloud'] and a10['afterFrame'].get('moving'):a10['status']='REMOTE_SCRUB_OBSERVED'
  writeExtra()
  if a.kind=='mobile':
   c=actions['P20']={'status':'NOT VERIFIED','before':sample(),'beforeCloud':clocks()};found=press(['横屏全屏','全屏播放'])
   if not found:reveal();found=press(['横屏全屏','全屏播放'])
   if found:
    time.sleep(3);c['fullscreenFrame']=sample();c['fullscreenClocks']=timeLabels();sh('input','keyevent','4');time.sleep(3);c['backFrame']=sample();c['afterCloud']=clocks()
    if c['before'].get('moving') and c['fullscreenFrame'].get('moving') and c['backFrame'].get('moving'):c['status']='NATIVE_INLINE_FULLSCREEN_RETURN_OBSERVED'
   actions['P19']={'status':'NOT APPLICABLE'}
  else:
   c=actions['P19']={'status':'NOT VERIFIED','switches':[]};actions['P20']={'status':'NOT APPLICABLE'}
   for line in ['backup1','backup2','local']*2:
    if not press(['线路','播放线路','换线','切换线路']):reveal()
    if not any(textOf(n)==line for n in ui()) and not press(['线路','播放线路','换线','切换线路']):break
    before=request()['counters'];ok=press([line]);time.sleep(2);fr=sample();delta=request()['counters'].get(('sample' if line=='local' else line)+'.requests',0)-before.get(('sample' if line=='local' else line)+'.requests',0)
    c['switches'].append({'requested':line,'remoteConfirmed':ok,'originRequests':delta,'nativeFrame':fr});writeExtra()
    if not ok or not fr.get('moving') or delta<=0:break
   if len(c['switches'])==6 and all(v['remoteConfirmed']and v['originRequests']>0 and v['nativeFrame'].get('moving')for v in c['switches']):c['status']='REPEATED_NATIVE_REMOTE_SWITCH_OBSERVED'
  writeExtra()
 except Exception as ex:summary['blocker']=str(ex)[:100] if isinstance(ex,RuntimeError)else type(ex).__name__;writeExtra()

print([(x['case'],x['status']) for x in rows])
