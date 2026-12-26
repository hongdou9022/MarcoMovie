"""Run from the project tree with JDK 17 or 21. Each sample prints elapsed ns for
200 scoped reads, elapsed ns for 1000 owner lookups, and a length checksum.
Uses temporary Java fixtures and a local HTTPS server. No device or site data.
"""
from pathlib import Path
import ast
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
os.chdir(root)
baseline_commit = "e50c09e005b643c528cfcd09b307d8cc31c59ede"
for ed in ['mobile','tv']:
 runner=root/('android-'+ed)/'tests/run_cloudtv_client_flow_checks.py'
 source = root/('android-'+ed)/'src/main/java/com/cloud/movie'
 if ed == 'tv': source /= 'tv'
 check='android-'+ed+'/tests/CloudTvClientFlowChecks.java'
 def baseline(f):return subprocess.check_output(['git','show',baseline_commit+':'+f]).decode('utf-8')
 for useNew in (False,True):
  with tempfile.TemporaryDirectory(prefix='ct23bench-') as base:
   w=Path(base)
   # Compile the *whole* dependency list from the measured revision. Mixing a new
   # website metadata model or a current account stub with the old session breaks javac.
   run = runner.read_text('utf8') if useNew else baseline(runner.relative_to(root).as_posix())
   sources = next(ast.literal_eval(node.value) for node in ast.parse(run).body
                  if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'src'
                                                         for t in node.targets))
   for name in sources:
    f = source/(name+'.java')
    text = f.read_text('utf8') if useNew else baseline(f.relative_to(root).as_posix())
    (w/f.name).write_text(text,'utf8')
   test = (root/check).read_text('utf8') if useNew else baseline(check)
   expr='s.accountScope()' if ed=='tv' else 's.owner()'
   mark=' String ka="ct@"+oldOwner'
   assert test.count(mark) == 1
   test=test.replace(mark, ''' JSONArray bench=new JSONArray();
 for(int i=0;i<200;i++)bench.put(new JSONObject().put("site","ct@"+oldOwner+"@ct_A").put("id",Integer.toString(i)).put("position",15000).put("episode","第3集"));
 bench.put(new JSONObject().put("site","ct@foreign@ct_A"));
 raw.edit().putString(Prefs.WATCH_HISTORY,bench.toString()).apply();
 int checksum=0;
 for(int k=0;k<4;k++){
 long t=System.nanoTime();
 for(int i=0;i<200;i++)checksum+=aView.getString(Prefs.WATCH_HISTORY,"[]").length();
 long read=System.nanoTime()-t;t=System.nanoTime();
 for(int i=0;i<1000;i++)checksum+='''+expr+'''.length();
 long hash=System.nanoTime()-t;
 if(k>0)System.out.println("sample "+read+" "+hash+" "+checksum);
 }
 '''+mark)
   (w/Path(check).name).write_text(test,'utf8')
   run=run.replace("str(base/(f+'.java'))", "str(bench/(f+'.java'))").replace("str(ed/'tests/CloudTvClientFlowChecks.java')","str(bench/'CloudTvClientFlowChecks.java')").replace('[411,800]','[411]')
   assert 'bench/(f+' in run and "bench/'CloudTvClientFlowChecks.java'" in run, 'fixture paths changed'
   print(ed,'after' if useNew else 'baseline',flush=True)
   exec(compile(run,str(runner),'exec'),{'__file__':str(runner),'bench':w})
