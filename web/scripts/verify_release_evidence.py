"""Offline release-evidence checker. A passing structure is not a substitute for a human witness.
No deployment, network, credentials, device access or production read is performed."""
import argparse,hashlib,json,re,sys
from datetime import datetime,timedelta
from pathlib import Path
KINDS=('android_phone','android_pad','android_tv','windows','ios_phone','ios_pad');SENDERS=('android_phone','android_pad','ios_phone','ios_pad')
EXPECT={'login','subscription','settings','danmu','play','logout'}
EXTRA={'windows':{'multi_window','keyboard_fullscreen','restart'},'android_phone':{'account_switch','push','both_abis'},'android_pad':{'rotate','split_screen','push'},'android_tv':{'abi32','dpad','first_frame_ack','reject','retry'},'ios_phone':{'keychain','foreground','push','xcode_device'},'ios_pad':{'multi_window','push','xcode_device'}}
def inspect(p):
    doc=json.loads(p.read_text('utf-8'));base=p.parent.resolve();missing=[]
    def require(c,n):
        if not c:missing.append(n)
    def evidence(x,n):
        a=x.get('evidence',[]);require(bool(a),n+' evidence missing')
        for item in a:
            if not isinstance(item,dict):missing.append(n+' invalid artifact');continue
            path=(base/item.get('path','')).resolve()
            if path==base or not path.is_relative_to(base) or not path.is_file():missing.append(n+' missing/local-only artifact');continue
            with path.open('rb') as f:actual=hashlib.file_digest(f,'sha256').hexdigest()
            require(actual==item.get('sha256'),n+' hash mismatch')
    require(doc.get('schema')==1,'schema');require(doc.get('stage')=='preproduction','stage');require(isinstance(doc.get('revision'),str) and bool(re.fullmatch('[a-f0-9]{40}',doc['revision'])),'full Git revision')
    for g in [f'G{i}' for i in range(7)]:
        d=doc.get('gates',{}).get(g,{});require(d.get('approved') is True,g+' not approved');evidence(d,g)
    for k in KINDS:
        d=doc.get('devices',{}).get(k,{});require(d.get('physicalOrNative') is True,k+' no target run');require(bool(re.fullmatch('[a-f0-9]{64}',str(d.get('releaseDigest','')))),k+' no release digest')
        for t in sorted((EXPECT|EXTRA[k])-set(d.get('tested',[]))):missing.append(k+' '+t)
        evidence(d,k)
    for k in SENDERS:
        d=doc.get('handoffs',{}).get(k,{});measured=d.get('actualSeconds');require(d.get('receiver')=='android_tv' and d.get('episode')==3 and d.get('targetSeconds')==95,k+' invalid handoff case')
        # Fixture is generated with a one-second GOP. Change the fixture and reviewer must reapprove tolerance.
        require(isinstance(measured,(int,float)) and not isinstance(measured,bool) and abs(measured-95)<=1,k+' 95s handoff not measured')
        require(d.get('rejectedWithoutInterrupt') is True,k+' rejection not witnessed');evidence(d,k+' handoff')
    d=doc.get('migration',{})
    for k in ('oldDataApproved','countsReconciled','teamApprovedCohort','rollbackRehearsed'):require(d.get(k) is True,'migration '+k)
    try:
        t=datetime.fromisoformat(d.get('shanghaiMidnightObserved',''));valid=t.utcoffset()==timedelta(hours=8) and t.hour==0 and t.minute==0
    except (ValueError,TypeError):valid=False
    require(valid,'actual Shanghai midnight');evidence(d,'migration')
    return missing
def main():
    args=argparse.ArgumentParser();args.add_argument('--manifest',required=True,type=Path);a=args.parse_args()
    try:fail=inspect(a.manifest.resolve())
    except (OSError,ValueError,TypeError) as e:print('Invalid local manifest:',type(e).__name__);return 2
    if fail:
        print('NOT RELEASED:',len(fail),'missing checks');print('\n'.join(fail));return 2
    print('Offline evidence checklist complete; designated reviewers still approve release.');return 0
if __name__=='__main__':sys.exit(main())
