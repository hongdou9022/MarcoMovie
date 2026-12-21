"""Measure the controlled HTTP fixture itself. These are NOT native-player acceptance results."""
from concurrent.futures import ThreadPoolExecutor
from urllib import request,error
from pathlib import Path
import time,json,argparse
p=argparse.ArgumentParser();p.add_argument('--port',type=int,choices=(18981,18983),default=18981);args=p.parse_args();base='http://127.0.0.1:'+str(args.port)
def setmode(m):
 with request.urlopen(request.Request(base+'/qa/control?mode='+m,method='POST'),timeout=3)as r:assert r.status==204
def stats():
 with request.urlopen(base+'/qa/control',timeout=3)as r:return json.load(r)
def rangeget(route,span='0-31'):
 req=request.Request(base+'/'+route+'.mp4',headers={'Range':'bytes='+span})
 try:
  with request.urlopen(req,timeout=5)as r:return (r.status,r.headers.get('Retry-After'),len(r.read(64)))
 except error.HTTPError as e:return (e.code,e.headers.get('Retry-After'),0)
assert stats()['scenario']=='normal'
results={};target=Path(__file__).resolve().parent/'al14-evidence/fault-origin-check.json'
try:
 for mode,status in [('gone',410),('missing',404),('limited',429),('allMissing',404),('retryOnce',410),('unmatchable',404)]:
  setmode(mode);pri=rangeget('sample');alt=rangeget('backup1')
  assert pri[0]==status and alt[0]==(404 if mode=='allMissing' else 206)
  assert mode!='limited' or pri[1]=='3'
  if mode=='retryOnce':assert rangeget('sample')[0]==206
  if mode=='unmatchable':
   with request.urlopen(base+'/cms?ac=detail&ids=101',timeout=3)as r:
    d=json.load(r)['list'][0]['vod_play_url'].split('$$$')
    assert 'Episode 01' in d[0] and all('Episode 01' not in x and 'Episode 03' in x for x in d[1:])
  results[mode]={'first':pri[0],'other':alt[0],'retryAfter':pri[1]}
 for mode,minpause in [('stream3',2.6),('stream10',13.5),('streamRepeat',3.7)]:
  setmode(mode);before=stats()['counters'];start=time.monotonic();last=start;gaps=[];n=0;first=None
  with request.urlopen(request.Request(base+'/sample.mp4',headers={'Range':'bytes=0-3999999'}),timeout=22)as r:
   assert r.status==206
   while n<4000000:
    value=r.read(8192);now=time.monotonic()
    if not value:break
    if first is None:first=now-start
    if now-last>2:gaps.append(round(now-last,3))
    last=now;n+=len(value)
    if (len(gaps)>=3 if mode=='streamRepeat' else bool(gaps)):break
  assert max(gaps or [0])>=minpause,(mode,gaps)
  extra=stats()['counters'];results[mode]={'firstChunkSeconds':round(first,3),'laterTransferGapsSeconds':gaps,'bytesAtObservation':n,'injectedOriginGaps':extra.get('sample.injectedGaps',0)-before.get('sample.injectedGaps',0)}
finally:setmode('normal')
target.write_text(json.dumps({'basis':'localhost owned media HTTP payload trace, NOT an Android decoder or Cloudflare traffic','results':results},indent=2),'utf8');print(results)
