"""Read-only with respect to APKs, devices, test runs and data. Regenerates the local handoff on actual changes."""
from pathlib import Path
from datetime import datetime,timezone
from time import monotonic,sleep
import json,argparse,subprocess,sys,os
p=argparse.ArgumentParser();p.add_argument('--max-minutes',type=int,default=135);a=p.parse_args();assert 1<=a.max_minutes<=180
d=Path(__file__).resolve().parent;ev=d/'al14-evidence';root=d.parents[2];ledger=ev/'stage-ledger.json';deadline=monotonic()+60*a.max_minutes
def get(name):
 try:return json.loads((ev/name).read_text('utf8'))
 except (OSError,ValueError):return {}
def call(name):subprocess.run([sys.executable,'-X','utf8',str(d/name)],cwd=root,check=True,stdout=subprocess.DEVNULL)
def status():
 e=get('latest-endurance-terminal.json');j=get('joint-device-r1.json');post=get('post-long-r1.json');ends=e.get('devices',{})
 s={'post':{k:v.get('status')for k,v in post.items()},'jointStages':list(j.get('stages',{})),'jointBlocker':j.get('blocker'),'endurance':{k:[v.get('status'),v.get('naturalEnd',{}).get('passed')]for k,v in ends.items()},'enduranceBlocker':e.get('blocker')}
 done=bool(e.get('blocker')) or (len(ends)==2 and all(v.get('status')=='not passed' or v.get('status')=='complete native interval'and 'naturalEnd'in v for v in ends.values()))
 return s,done
def flush(rows):
 tmp=ledger.with_suffix('.tmp-'+str(os.getpid()));tmp.write_text(json.dumps({'basis':'local stage handoff journal from observed test JSON; no control of devices or real site','rows':rows},ensure_ascii=False,indent=2),'utf8');tmp.replace(ledger)
rows=get('stage-ledger.json').get('rows',[]);last=rows[-1].get('observed') if rows else None
while True:
 s,done=status();expired=monotonic()>=deadline
 if s!=last or expired:
  call('al14-client-settings-budget.py');call('al14-update-results.py');now=datetime.now().astimezone().isoformat(timespec='seconds');last=s
  rows.append({'at':now,'observed':s,'terminalDeviceWorkflowEnded':done,'clockLimitReached':expired});flush(rows)
  if done or expired:
   note='：限时结束，不能推定剩余门通过。' if expired and not done else '：现有设备工作流已返回，不能推定 S2～S6 通过。'
   with (d/'al14-execution-plan.md').open('a',encoding='utf8',newline='\n') as h:
    h.write('\n\n### AL14 设备证据续接 '+now+'\n最后完整通过 S1 本地'+note+'详见 al14-delivery-status.md、al14-evidence/stage-ledger.json、latest-endurance-terminal.json；未完成身份逐例四维、故障逐项实证、原库预算、实际 CF 账单/实体设备/可信第三方源。下一条核对命令：`python -X utf8 docs/client-upgrade/android-library/al14-update-results.py`。不自动重置或覆盖任何个人包和数据。\n')
 if done or expired:break
 sleep(15)
