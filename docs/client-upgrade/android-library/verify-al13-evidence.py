"""Check evidence consistency (does NOT install or emulate an Android device)."""
import argparse,hashlib,json,re
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--checkout',type=Path);p.add_argument('--require-runtime',action='store_true');args=p.parse_args()
root=Path(__file__).resolve().parent
data=json.loads((root/'al13-evidence.json').read_text('utf8'))
assert not data['deployment'] and not data['physicalHardware']
for kind,a in data['apks'].items():
 assert set(a['abi'])==({'armeabi-v7a','arm64-v8a'} if kind=='mobile' else {'armeabi-v7a'})
 assert a['crc'] and a['verifiedDexAndNative']>0
 for scope in ('originalVerification','isolatedVerification'):
  assert a[scope]['alignment'] and all(any(f'using v{i} ' in x and ': true' in x for x in a[scope]['signature']) for i in (1,2,3))
 if args.checkout:
  apk=args.checkout/'dist'/a['package'];assert hashlib.sha256(apk.read_bytes()).hexdigest()==a['sha256'],apk
for kind,r in data['testScripts'].items():
 assert len(r)==len({x['suite'] for x in r}),kind
for k,r in {**data['mobilePlayback'],**data.get('tvPlayback',{})}.items():
 if 'stableTimedProgress' not in r:continue
 assert r['stableTimedProgress']==sum(x['operation'].startswith('progress.') for x in r['steadyOperations'])
 assert 0<=r['moving']<=r['samples'] and r['durationSec']>0
 if r['end'] and r['before'] and not r['steadyOperations']:assert r['before']['revision']==r['end']['revision'],k
 for v in r['steadyOperations']:assert v in data['events']
if args.require_runtime:
 for platform,ks in {'mobilePlayback':['mF60','mFdefault','mF90'],'tvPlayback':['tF60','tF90','tFdefault']}.items():
  for key in ks:
   m=data[platform][key]
   kind='mobile' if platform=='mobilePlayback' else 'tv'
   setup=data['runtimeSetups'][key]
   assert (setup.get('sha') or setup.get('variantSha'))==data['apks'][kind]['variantSha'], key
   assert data['onDeviceInstall'][kind]['installedQaSha256']==data['apks'][kind]['variantSha'],key
   assert m['before']['interval']==setup['cap'], key
   assert m['durationSec']>=600 and m['allForeground'] and m['samePid'] and m['moving']>=20, key
   assert m['stableTimedProgress']==0 and m['before']['revision']==m['end']['revision'], key
 for key in ['phoneToTV','tvToPhone']:
  m=data['crossDevice'][key]
  assert m['matchesWithin25s'] and len(m['nativeFrames'])==2 and m['nativeFrames'][1]['seconds']>m['nativeFrames'][0]['seconds'],key
for m in re.findall(r'!\[[^]]*\]\(([^)]+)\)',(root/'al13-report.md').read_text('utf8')):assert (root/m).is_file(),m
print('PASS AL13 evidence, artifact signatures and image references; device runs were not replayed.')
