"""Native joint round after both deep fault passes/observations end. Only synthetic site and SHA-owned QA apps."""
from pathlib import Path
from urllib import request
from xml.etree import ElementTree as T
from PIL import Image,ImageChops,ImageStat
import argparse,os,re,json,time,subprocess,sys,io,hashlib
p=argparse.ArgumentParser();p.add_argument('--wait-minutes',type=int,default=0);p.add_argument('--resume-pending',action='store_true');args=p.parse_args();assert 0<=args.wait_minutes<=100
here=Path(__file__).resolve().parent;root=here.parents[2];os.chdir(root);ev=here/'al14-evidence';lab=root/'build/al14-lab';out=ev/'joint-device-r1.json';pending=json.loads(out.read_text('utf8')) if out.is_file() else None
if args.resume_pending:assert pending and set(pending.get('stages',{}))=={'start'} and not pending.get('blocker'),'Refuse already-started native flow'
else:assert pending is None and os.environ.get('AL14_SYNTHETIC_PASSWORD')
q={'basis':'two native isolated packages selecting two synthetic website-delivered sites, never the real 8787 provider','stages':{}};ser={'mobile':'127.0.0.1:16384','tv':'emulator-5580'};ad=str(Path(os.environ['ANDROID_HOME'])/'platform-tools/adb.exe')
def save(k,data):q['stages'][k]=data;temp=out.with_suffix('.tmp');temp.write_text(json.dumps(q,indent=2,ensure_ascii=False),'utf8');temp.replace(out)
def adb(k,*a):return subprocess.check_output([ad,'-s',ser[k],*map(str,a)],timeout=23,stderr=subprocess.DEVNULL)
def shell(k,*a):return adb(k,'shell',*a).decode('utf8','replace').strip()
def owned(k):
 pkg='local.al14.'+k;s=shell(k,'dumpsys','activity','activities')
 return any(pkg in z and any(x in z for x in ('mResumedActivity','topResumedActivity','ResumedActivity:')) for z in s.splitlines())
def ui(k):
 if not owned(k):return []
 for x in range(2):
  try:
   b=adb(k,'exec-out','uiautomator','dump','/dev/tty');return [n for n in T.fromstring(b[b.index(b'<?xml'):b.rindex(b'</hierarchy>')+12]).iter('node') if n.get('package')=='local.al14.'+k]
  except Exception:time.sleep(.25)
 return []
def label(n):return n.get('text') or n.get('content-desc') or ''
def choose(k,words,loose=False):
 ns=ui(k)
 if any(x in words for x in ['继续播放','立即播放','播放此集']) and any(label(n).strip().startswith('Local Test Series')for n in ns)and any('Local playback fixture'in label(n) or 'Local alternate fixture'in label(n)for n in ns):
  ok=next((n for n in ns if n.get('clickable')=='true' and re.match(r'^(?:播放|续播|继续播放)\s*[·•]\s*第\s*\d+\s*集',label(n).strip())),None)
  if ok is not None:
   x,y,z,w=map(int,re.findall(r'-?\d+',ok.get('bounds')));shell(k,'input','tap',(x+z)//2,(y+w)//2);time.sleep(.55);return True
 for w in words:
  n=next((n for n in reversed(ns) if (w in label(n) if loose else w==label(n))),None)
  if n is None:continue
  a,b,c,d=map(int,re.findall(r'-?\d+',n.get('bounds')));shell(k,'input','tap',(a+c)//2,(b+d)//2);time.sleep(.7);return w
 return None
def launch(k):
 pkg='local.al14.'+k;shell(k,'am','start','-n',pkg+'/com.pilipala.marcomovie.MainActivity');time.sleep(2)
def tools(k,tag,which,extra):
 with (lab/('joint-r1-'+k+'-'+tag+'.log')).open('wb')as fd:r=subprocess.run([sys.executable,'-X','utf8',str(here/which),*extra],cwd=root,stdout=fd,stderr=subprocess.STDOUT,timeout=180)
 if r.returncode:raise RuntimeError(k+': '+tag+' failed; sanitized local test log retained')
def svc(path,mode=None):
 url='http://127.0.0.1:18971/qa/'+path+('?mode='+mode if mode else '')
 with request.urlopen(request.Request(url,method='POST' if mode else 'GET'),timeout=5)as s:return None if mode else json.load(s)
def snap():
 data=svc('library');assert data['origin']=='isolated fixture only'
 return {'revision':(data.get('state') or {}).get('revision',0),'rows':[{k:v for k,v in r.items() if k in ('kind','key','media','episode','source','position','duration','edition','status','match','rev')} for r in data['entities']]}
def audio(k):
 pid=shell(k,'pidof','local.al14.'+k);return bool(pid) and any('/'+pid+' ' in z and 'state:started' in z for z in shell(k,'dumpsys','audio').splitlines())
def frame(k):
 im=Image.open(io.BytesIO(adb(k,'exec-out','screencap','-p'))).convert('RGB');w,h=im.size;return im.crop((w//5,h//6,w*4//5,h*2//5 if k=='mobile' and h>w else h*4//5)).resize((128,64))
def playing(k):
 if not owned(k) or not audio(k):return {'audio':False,'moving':False}
 f=frame(k);time.sleep(.85);delta=round(sum(ImageStat.Stat(ImageChops.difference(f,frame(k))).mean)/3,3);labels=[]
 for n in ui(k):
  z=label(n)
  if re.fullmatch(r'\s*\d{1,2}:\d{2}(?::\d{2})?(?:\s*/\s*\d{1,2}:\d{2}(?::\d{2})?)?\s*',z):labels.append(z)
 return {'audio':True,'moving':delta>0,'delta':delta,'visibleClock':labels}
def boundary(k):
 if not owned(k):return
 # A genuine Activity background boundary, not a fabricated cloud event or abrupt kill.
 shell(k,'input','keyevent',3);time.sleep(4)
def init(k):
 prev=18980 if k=='mobile' else 18982
 assert any(x.split()[-2:]==['tcp:18940','tcp:'+str(prev)] for x in adb(k,'reverse','--list').decode().splitlines())
 tools(k,'verify-latest','al14-verify-install.py',['--replace-owned','--prior','final','--phase','joint','--kind',k])
 adb(k,'reverse','tcp:18940','tcp:18970');adb(k,'reverse','tcp:18971','tcp:18971');launch(k)
 tools(k,'login','al14-device-native.py',[k,'login','--run','r3'])
def navHistory(k):
 launch(k)
 for _ in range(4):
  ns=ui(k)
  if any('上次异常退出'in label(n) for n in ns):
   if not choose(k,['暂不提交','稍后处理']):shell(k,'input','keyevent','4')
   time.sleep(.4);continue
  break
 if not choose(k,['历史','观看历史']):
  if not choose(k,['Local Test Series S01'],True):return 'no native history card'
 else:
  for z in range(9):
   if choose(k,['Local Test Series S01'],True):break
   time.sleep(.8)
  else:return 'history did not project after login'
 for _ in range(12):
  if owned(k) and audio(k):return 'native playback'
  choose(k,['继续播放','开始播放','续播','播放此集','从上次位置继续','立即播放'])
  time.sleep(.7)
 return 'no decoded audio; did NOT confirm uncertain identity'
save('start','waiting for final-candidate device fault observations; no device touched')
end=time.monotonic()+60*args.wait_minutes
try:
 while True:
  pp=ev/'post-long-r1.json';s=json.loads(pp.read_text('utf8')) if pp.is_file() else {}
  if any(v.get('status')=='blocked' for v in s.values()):raise RuntimeError('Prior device fault run was blocked; joint test left untouched')
  if all(s.get(k,{}).get('status','').startswith('fault observations recorded') for k in ser):break
  if time.monotonic()>=end:raise RuntimeError('Previous device testing still active; no takeover')
  time.sleep(8)
 baseline=snap();assert not baseline['rows'] and svc('control')['scenario']=='normal'
 init('mobile');before=snap();tools('mobile','search-only','al14-device-native.py',['mobile','search','--run','r3']);after=snap()
 save('mobileNativeSearch',{'before':before,'after':after,'noLibraryWrites':before==after})
 if before!=after:raise RuntimeError('Search changed viewing library')
 pkg='local.al14.mobile';shell('mobile','am','force-stop',pkg);launch('mobile')
 tools('mobile','origin-primary','al14-device-native.py',['mobile','play','--run','r3','--fixture-site','primary'])
 p=playing('mobile');save('mobileInitialFrame',p)
 if not p.get('moving'):raise RuntimeError('Mobile did not show moving owned video')
 time.sleep(32);save('mobileContinues',playing('mobile'));boundary('mobile');s1=snap();save('mobileBoundary',s1)
 if not any(r.get('kind')=='progress' and r.get('position',0)>0 for r in s1['rows']):raise RuntimeError('No real mobile progress boundary observed')
 init('tv');svc('control','primaryWithdrawn');route=navHistory('tv');t=playing('tv');save('tvHistoryAfterWithdrawal',{'navigation':route,'frame':t,'originCounters':svc('control')['counters']})
 if not t.get('moving'):raise RuntimeError('TV fallback after original source withdrawal not verified')
 time.sleep(36);save('tvDuringObservation',playing('tv'));boundary('tv');s2=snap();save('tvBoundary',s2)
 svc('control','normal');launch('mobile');route=navHistory('mobile');p=playing('mobile');save('phoneReturn',{'navigation':route,'frame':p,'cloud':snap()})
 q['note']='Compare exact timestamps/source ownership from retained D1 and visible clocks. No observed device clock must be interpreted as zero.'
except Exception as ex:q['blocker']=str(ex)[:175] if isinstance(ex,(RuntimeError,AssertionError)) else type(ex).__name__
finally:
 # The fixture is only acquired after both independent runs end. Never reset it when another run owns it.
 if 'mobileBoundary' in q['stages']:
  try:svc('control','normal')
  except Exception:pass
 save('closed',True)
print('joint partial' if 'blocker' in q else 'joint observations available')
if 'blocker'in q:raise SystemExit(1)
