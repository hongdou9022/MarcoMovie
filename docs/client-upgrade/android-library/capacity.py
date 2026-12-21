"""Recalculate illustrative daily demand. This uses measured local per-call costs, not an invoice."""
import json
import math
from pathlib import Path
source = Path(__file__).resolve().parents[1] / 'web-sync'
def read(name):
    return json.loads((source/name).read_text(encoding='utf-8'))
m = read('capacity-evidence-local.json')['metrics']
budget = read('budget-evidence-local.json')
assert budget['allDayTVFloor']['requests'] == 246860
for row in budget['scenarios']:
    if row['interval'] != 90:
        continue
    h = row['hoursPerUser']
    old = math.ceil(10*h*.4*3600/7)
    # 10 foreground sessions per day with one fast ramp each, then 45s per idle claim.
    sec = h*.4*3600
    new = 10*(6+math.floor((sec-(1+3+3+7+15+30))/45))
    # Conservative extra allowance: capabilities and state once every 5 minutes of active playback.
    checks = math.ceil(10*h*12)
    estimate = dict(row['whole'])
    estimate['requests'] += new-2*old+2*checks
    for key in ('reads','writes'):
        estimate[key] = math.ceil(estimate[key]-old*(m['base_pairs'][key]+m['base_claim'][key])
            +new*m['base_claim'][key]+checks*m['burst_30_states'][key])
    print(h,'hours',new,'claims',estimate)
    if h==4:
        ticks=row['progressWrites']
        retries=row['retries']-math.ceil((10*h*2+30)*.02)
        removed=max(2,round(m['cron_expired']['writes']/30))
        print('No regular ticks, same events and original TV model',
              row['whole']['requests']-ticks-retries,
              round(row['whole']['reads']-ticks*(m['steady_tick']['reads']+5)-retries*m['lost_response_replay']['reads']),
              row['whole']['writes']-ticks*(m['steady_tick']['writes']+removed))
