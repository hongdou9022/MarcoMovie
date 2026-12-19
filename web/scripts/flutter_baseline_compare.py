"""Compare pre-existing Flutter regression failures on identical SDK, fixtures and generated Runner.
Operates only inside the named ignored QA checkout, never on the user's real Flutter tree."""
from pathlib import Path
import os, subprocess, argparse, re
R=Path(__file__).resolve().parents[2];ART=(R/'web/artifacts').resolve()
def main():
    p=argparse.ArgumentParser();p.add_argument('--qa',type=Path,required=True);p.add_argument('--sdk',type=Path,required=True);a=p.parse_args();q=a.qa.resolve();sdk=a.sdk.resolve()
    if not q.is_relative_to(ART) or q.name!='flutter' or (q/'.git').exists():raise SystemExit('Requires an isolated generated QA Flutter checkout under web/artifacts')
    keys=['lib/core/secure_credential_store.dart','lib/core/storage_service.dart','lib/ui/adaptive_shell.dart','lib/ui/player_screen.dart','lib/ui/windows_shell.dart','test/home_loading_test.dart']
    initial=(ART/'windows347-suite-all.log').read_text('utf-8',errors='replace').splitlines()
    cases=sorted(set(k.group(1) for line in initial if '[E]' in line and (k:=re.search(r'/test/([\w_]+\.dart)',line))))
    if not cases:raise SystemExit('No recorded failing file')
    env=dict(os.environ,CI='true',FLUTTER_SUPPRESS_ANALYTICS='true',FLUTTER_ROOT=str(sdk))
    cmd=[str(sdk/'bin/cache/dart-sdk/bin/dart.exe'),str(sdk/'bin/cache/flutter_tools.snapshot'),'--no-version-check','test','--no-pub','--concurrency=4','--reporter=expanded']
    try:
        for key in keys:(q/key).write_bytes(subprocess.check_output(['git','show','HEAD:flutter/'+key],cwd=R))
        with (ART/'windows347-pristine-baseline.log').open('wb') as log:
            status=subprocess.run([*cmd,*['test/'+x for x in cases]],cwd=q,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=400).returncode
        print('Baseline head',subprocess.check_output(['git','rev-parse','--short','HEAD'],cwd=R,text=True).strip(),'files',len(cases),'status',status)
    finally:
        for key in keys:(q/key).write_bytes((R/'flutter'/key).read_bytes())
    with (ART/'windows347-final-suite.log').open('wb') as log:
        status=subprocess.run(cmd,cwd=q,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=800).returncode
    def results(f):
        text=f.read_text('utf-8',errors='replace').splitlines()
        failures=set()
        for line in text:
            if '[E]' in line:
                m=re.search(r'/test/(.+?) \[E\]',line)
                if m:failures.add(m.group(1))
        tail=next((x for x in text[::-1] if 'Some tests failed' in x or 'All tests passed!' in x),'Incomplete run')
        return failures,tail
    old,ot=results(ART/'windows347-pristine-baseline.log');new,nt=results(ART/'windows347-final-suite.log')
    print('Unmodified baseline targeted:',ot);print('Current full:',nt);print('New failures compared with executed baseline:',sorted(new-old));print('Previous failures absent in final:',sorted(old-new))
    if new-old:raise SystemExit(1)
if __name__=='__main__':main()
