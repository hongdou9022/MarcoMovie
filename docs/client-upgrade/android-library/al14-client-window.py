"""Window during the existing P01 runs: read-only counts of dedicated fixture traffic, own package RSS/PSS.
Does not reset counters, issue service requests or change playback; power/physical-device metrics not inferred."""
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
import argparse,datetime as dt,time,json,sys,re,subprocess,os
p=argparse.ArgumentParser();p.add_argument('--run',choices=['r1','r2','r3'],required=True);p.add_argument('--minutes',type=int,default=40);args=p.parse_args();assert 1<=args.minutes<=60
here=Path(__file__).resolve().parent;root=here.parents[2];ev=here/'al14-evidence';adb=Path(os.environ['ANDROID_HOME'])/'platform-tools/adb.exe'
def watch(k):
 serial,log={'mobile':('127.0.0.1:16384','mobile-server.out'),'tv':('emulator-5580','long-server.out')}[k]
 pkg='local.al14.'+k;out=ev/f'client-window-{k}-{args.run}.json';assert not out.exists()
 start=time.monotonic();lfile=root/'build/al14-lab'/log;p01=ev/f'frames-final-{k}-r1.json';rows=[]
 def totals():
  c=Counter()
  for l in lfile.read_text('utf8',errors='replace').splitlines():
   m=re.match(r'^(GET|POST) (/api/v2/[a-zA-Z0-9/_-]+) ([1-5][0-9][0-9])$',l)
   if m:c[m[1]+' '+m[2]+' '+m[3]]+=1
  return c
 def mem():
  try:
   s=subprocess.check_output([str(adb),'-s',serial,'shell','dumpsys','meminfo',pkg],timeout=12,stderr=subprocess.DEVNULL).decode('utf8','replace')
   vals={}
   for key in ('TOTAL PSS','TOTAL RSS'):
    m=re.search(key+r':\s*([\d,]+)',s)
    if m:vals[key]=int(m[1].replace(',',''))
   return vals
  except Exception:return {}
 def sig():
  try:
   raw=json.loads(p01.read_text('utf8'));row=raw['samples'][-1]
   return len(raw['samples']),('error'in row or not row.get('audio') or row.get('pixelDelta',0)<=0 or not row.get('samePid')),row.get('serviceSharedCounts',{})
  except (ValueError,OSError,IndexError,KeyError):return 0,False,{}
 begin=dt.datetime.now(dt.timezone.utc).isoformat();base=totals();n0,bad,s0=sig();assert not bad and 0<n0<61
 def persist(end=False):
  n,bad,s1=sig();age=round(time.monotonic()-start,2);r={'basis':'independent localhost service for each isolated Android device, measured SUBWINDOW, not all-day Cloudflare billing','beginUtc':begin,'elapsedSeconds':age,'startedAtP01SampleCount':n0,'endedAtP01SampleCount':n,'lastSeenP01Failure':bad,'rows':rows,'workerRequests':dict(totals()-base),'initialMediaCounts':s0,'lastMediaCounts':s1,'closed':end};out.write_text(json.dumps(r,indent=2),'utf8')
 while True:
  n,bad,_=sig();age=time.monotonic()-start
  if not rows or age-rows[-1]['elapsedSeconds']>=115:
   rows.append({'elapsedSeconds':round(age,2),'ownPackageKiB':mem()})
  end=bad or n>=61 or age>=args.minutes*60
  persist(end)
  if end:break
  time.sleep(12)
with ThreadPoolExecutor(max_workers=2) as pool:list(pool.map(watch,['mobile','tv']))
