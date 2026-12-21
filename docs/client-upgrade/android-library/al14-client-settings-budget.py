"""AL14: offline calibration of ordinary settings traffic using isolated Android native playback.
Artifact paths fixed and redacted. Uses existing observations; never contacts Cloudflare or a device."""
from pathlib import Path
from datetime import datetime,timezone
from math import ceil
import json,os
d=Path(__file__).resolve().parent;ev=d/'al14-evidence'
def read(path):
 try:return json.loads(path.read_text('utf8'))
 except (OSError,ValueError):return {}
def gets(m):
 return sum(v for k,v in m.items()if k.startswith('GET /api/v2/me/settings/') and k.endswith(' 200'))
def before(kind):
 q=read(ev/f'client-window-{kind}-r1.json')
 return {'successfulSettingsGETs':gets(q.get('workerRequests',{})),'intervalSeconds':q.get('elapsedSeconds',0),'closed':q.get('closed',False),'valid':bool(q and not q.get('lastSeenP01Failure',False)),'source':'native isolated earlier candidate / measured subwindow'}
def after(kind):
 q=read(ev/f'frames-final-{kind}-r3.json') or read(ev/f'frames-final-{kind}-r2.json');xs=q.get('samples',[]);first=q.get('initial',{}).get('workerRoutes',{});last=(xs[-1].get('serviceSharedCounts')or{}).get('workerRoutes',{}) if xs else {}
 return {'successfulSettingsGETs':gets(last)-gets(first),'intervalSeconds':xs[-1].get('elapsedS',0)if xs else 0,'closed':len(xs)==61,'valid':q.get('origin')=='endurance' and bool(xs)and all(x.get('audio') and x.get('samePid') and x.get('resumed') and x.get('pixelDelta',0)>0 for x in xs),'source':'native isolated latest signed code / foreground interval'}
stats={before.__name__:{k:before(k) for k in ('mobile','tv')},after.__name__:{k:after(k) for k in ('mobile','tv')}}
meta=read(d.parent/'web-sync/capacity-evidence-local.json')['metrics']['base_settings']
# The source is per request (see library-budget.mjs ref and capacity evidence); 401, fetch retry, device changes, auth or settings writes are excluded.
assert meta['failed']==0 and meta['calls']>0
cost={'d1RowsReadPerSuccessfulSettingsGET':meta['reads'],'d1RowsWrittenPerSuccessfulSettingsGET':meta['writes'],'localMeterSamples':meta['calls']}
hours={'mobile':24,'tv':16};baseline=480  # original 12 steady checks/h x 40 foreground device-hours; leave 30 launch checks untouched
pred={}
for stage,platforms in stats.items():
 for k,row in platforms.items():
  row['observedGETsPerHour']=round(row['successfulSettingsGETs']*3600/row['intervalSeconds'],2) if row['valid'] and row['intervalSeconds']>=900 else None
 if all(row['observedGETsPerHour']is not None for row in platforms.values()):
  expected=ceil(sum(row['successfulSettingsGETs']*3600/row['intervalSeconds']*hours[k] for k,row in platforms.items()))
  pred[stage]={'settingsEndpointOnlyProjectedRequestsDuringPlayback':expected,'d1RowsRead':ceil(expected*meta['reads']),'d1RowsWritten':ceil(expected*meta['writes']),'deltaVs480AssumedSteadyChecks':expected-baseline,'closedWindows':all(row['closed'] for row in platforms.values())}
elseNote='4h/day x 10 accounts, mobile 60% TV 40%, no tablet measured. Prior baseline 12 settings GET/hour plus 30 launch checks. Forecast concerns only successful settings GET during steady playback; it is not a whole-site total, paid bill or real daily traffic. Do not add these figures directly to the whole-site scenario. An unfinished interval is labelled provisional; a 180-second smoke run cannot be projected.'
out={'basis':elseNote,'atUtc':datetime.now(timezone.utc).isoformat(),'assumedForegroundHours':hours,'referenceSteadyChecks':baseline,'referenceExtraColdChecks':30,'localEndpointCost':cost,'windows':stats,'projection':pred}
target=ev/'client-settings-budget.json';tmp=target.with_suffix('.tmp-'+str(os.getpid()));tmp.write_text(json.dumps(out,indent=2),'utf8');tmp.replace(target)
print({s:{k:r['observedGETsPerHour'] for k,r in p.items()} for s,p in stats.items()})
