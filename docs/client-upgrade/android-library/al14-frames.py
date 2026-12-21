"""AL14 QA only. Samples a moving region of the video twice, without writing screenshots."""
import argparse,io,os,json,math,subprocess,time
from pathlib import Path
from PIL import Image,ImageChops,ImageStat
p=argparse.ArgumentParser();p.add_argument('kind',choices=['mobile','tv']);p.add_argument('--minutes',type=int,default=60);p.add_argument('--label',choices=['intermediate','s4','final'],required=True);p.add_argument('--run',choices=['r1','r2','r3'],default=None);p.add_argument('--origin',choices=['baseline','endurance'],default='baseline');a=p.parse_args()
assert 0<=a.minutes<=60
dev,pkg={'mobile':('127.0.0.1:16384','local.al14.mobile'),'tv':('emulator-5580','local.al14.tv')}[a.kind]
ad=Path(os.environ['ANDROID_HOME'])/'platform-tools/adb.exe'
def cmd(*args):return subprocess.check_output([str(ad),'-s',dev,*args],timeout=18,stderr=subprocess.DEVNULL)
def frame():
 im=Image.open(io.BytesIO(cmd('exec-out','screencap','-p'))).convert('RGB');w,h=im.size
 return im.crop((w//5,h//6,w*4//5,h*2//5 if a.kind=='mobile' and h>w else h*4//5)).resize((128,64))
r=[];start=time.monotonic();separate=a.kind=='mobile' and a.label=='final';port=18961 if separate else 18951;server=Path(__file__).resolve().parents[3]/'build/al14-lab'/('server.out' if a.label=='intermediate' else 'mobile-server.out' if separate else 'long-server.out')
if a.origin=='endurance':
 assert a.label=='final' and a.run in ('r2','r3');port=19001 if a.kind=='mobile' else 19003;server=Path(__file__).resolve().parents[3]/'build/al14-lab'/('endurance-'+a.kind+'.out')
def mem():
 import re
 try:
  v=cmd('shell','dumpsys','meminfo',pkg).decode('utf8','replace');return {k:int(m[1].replace(',','')) for k in ['TOTAL PSS','TOTAL RSS'] if (m:=re.search(k+r':\s*([0-9,]+)',v))}
 except Exception:return {}
def events():
 text=server.read_text('utf8',errors='replace'); extra={}
 if a.label!='intermediate':
  from urllib.request import urlopen
  try:
   with urlopen(f'http://127.0.0.1:{port}/qa/control',timeout=2) as f:extra=json.load(f).get('counters',{})
  except OSError:extra={'measurementUnavailable':True}
 routes={}
 if a.origin=='endurance':
  import re
  for z in text.splitlines():
   if re.fullmatch(r'(?:GET|POST) /api/v2/[a-zA-Z0-9/_-]+ [1-5][0-9]{2}',z):routes[z]=routes.get(z,0)+1
 return {'workerRoutes':routes,'media':extra,'syncAttempts':text.count('POST /api/v2/me/library/sync'),'progressSubmitted':sum('progress.' in s for s in text.splitlines() if s.startswith('EVENT '))}
ev0=events();out=Path(__file__).resolve().parent/'al14-evidence'/('frames-'+a.label+'-'+a.kind+('-'+a.run if a.run else '')+'.json')
if out.exists():raise SystemExit('Evidence name already exists; choose a fresh supported run ID.')
for n in range(a.minutes+1):
 time.sleep(max(0,start+n*60-time.monotonic()))
 try:
  pid=cmd('shell','pidof',pkg).decode().strip()
  fg=cmd('shell','dumpsys','activity','activities').decode('utf8','replace')
  resumed=any(pkg in l and any(x in l for x in ['mResumedActivity','topResumedActivity','ResumedActivity:']) for l in fg.splitlines())
  if not pid or not resumed:raise ValueError('isolated app not active')
  first=frame();time.sleep(.85);tail=frame()
  aud=cmd('shell','dumpsys','audio').decode('utf8','replace');playing=any('/'+pid+' ' in l and 'state:started' in l for l in aud.splitlines())
  r.append({'elapsedS':round(time.monotonic()-start,2),'samePid':not r or pid==old,'audio':playing,'resumed':resumed,'pixelDelta':round(sum(ImageStat.Stat(ImageChops.difference(first,tail)).mean)/3,4),'serviceSharedCounts':events(),**({'ownPackageKiB':mem()} if a.origin=='endurance' and n%5==0 else {})})
  old=pid
 except Exception as e:r.append({'elapsedS':round(time.monotonic()-start,2),'error':type(e).__name__})
 out.write_text(json.dumps({'basis':'owned generated clip; app process/audio/video pixels; service counters aggregate both devices; not physical hardware','origin':a.origin,'minutesRequested':a.minutes,'initial':ev0,'samples':r},indent=1),'utf8')
 if 'error' in r[-1] or not r[-1]['audio'] or r[-1]['pixelDelta']==0:break
if len(r)!=a.minutes+1 or any('error' in x or not x['audio'] or not x['samePid'] or not x['resumed'] or x['pixelDelta']<=0 for x in r):raise SystemExit('Full native moving video/audio run did not pass; partial evidence retained')
