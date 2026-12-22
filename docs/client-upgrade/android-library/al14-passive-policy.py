"""Execute actual independent production policy methods, not an emulated player's state machine."""
from pathlib import Path
import os,tempfile,subprocess,json,sys
root=Path(__file__).resolve().parents[3];sdk=Path(os.environ['ANDROID_HOME'])/'platforms/android-36/android.jar';out={}
for kind,stats,recovery,clock in [('mobile','MobileLineJournal','MobileVodRecovery','MobileTransferClock'),('tv','TvRouteHistory','TvPlaybackRecovery','TvHandoffClock')]:
 proj=root/('android-'+kind)
 src = proj/'src/main/java/com/pilipala/marcomovie'
 controls = (src/'PlaybackControls.java').read_text('utf8')
 action = 'trackPlayerSeek' if kind == 'mobile' else 'updateSeekDisplay'
 manual = controls.split('void recordUserSeek(int targetMs) {',1)[1].split('}',1)[0]
 assert 'ViewingLibrary.userSeek(a,targetMs)' in manual and action+'(targetMs)' in manual
 display = controls.split('private void '+action+'(int targetMs) {',1)[1].split('}',1)[0]
 assert 'ViewingLibrary.userSeek' not in display
 assert 'if (historyResume) '+action+'(seek)' in controls
 delayed = controls.split('if (pendingResumeMs > 0 && duration > 0)',1)[1]
 assert action+'(target)' in delayed.split('int actualPosition',1)[0]
 rows=[
 ('weights',f'Math.abs({stats}.score(1,1,1,1,1,1)-1)<0.00001'),
 ('reliability-weight',f'Math.abs({stats}.score(1,0,0,0,0,0)-.30)<0.00001'),
 ('fluency-weight',f'Math.abs({stats}.score(0,1,0,0,0,0)-.25)<0.00001'),
 ('first-frame-weight',f'Math.abs({stats}.score(0,0,1,0,0,0)-.15)<0.00001'),
 ('throughput-weight',f'Math.abs({stats}.score(0,0,0,1,0,0)-.10)<0.00001'),
 ('site-prior-weight',f'Math.abs({stats}.score(0,0,0,0,1,0)-.10)<0.00001'),
 ('title-history-weight',f'Math.abs({stats}.score(0,0,0,0,0,1)-.10)<0.00001'),
 ('clipped',f'{stats}.score(-9,-9,-1,0,-1,0)==0'),
 ('isolated-3s-stall',f'!{recovery}.eligible(1000,4000,0,1,0)'),
 ('threshold-8s',f'{recovery}.eligible(1000,9000,0,1,0)'),
 ('three-short-over-8',f'{recovery}.eligible(1000,4000,6000,3,0)'),
 ('two-short-no-hop',f'!{recovery}.eligible(1000,4000,6000,2,0)'),
 ('fast-5s',f'{recovery}.eligible(1000,6000,0,1,1)'),
 ('conservative-15s',f'!{recovery}.eligible(1000,10000,0,1,2)&&{recovery}.eligible(1000,16000,0,1,2)'),
 ('retry-after-header',f'{recovery}.retrySeconds(java.util.Collections.singletonMap("Retry-After",java.util.Arrays.asList("3")),0L)==3'),
 ('retry-after-date',f'{recovery}.retrySeconds(java.util.Collections.singletonMap("retry-after",java.util.Arrays.asList("Thu, 01 Jan 1970 00:00:09 GMT")),0L)==9'),
 ('retry-after-bad',f'{recovery}.retrySeconds(java.util.Collections.singletonMap("Retry-After",java.util.Arrays.asList("invalid")),0L)==60'),
 ('disabled',f'!{recovery}.eligible(1000,90000,22000,4,3)'),
 ('manual-seek-priority',f'{clock}.start(100000,120000,true,true,1500)==1500'),
 ('large-duration-contrast',f'!{clock}.comparable(100000,111000,true)'),
 ('no-cumulative-rewind',f'{clock}.start(47000,50000,true,false,-1)==47000'),
 ]
 floor = 'MobileTransferClock.resumeFloor' if kind == 'mobile' else 'TvHandoffClock.prerollEnd'
 rows.extend([
  ('preroll-keeps-cloud-time', f'{floor}(80943,83943)==83943'),
  ('short-preroll', f'{floor}(0,2000)==2000'),
  ('no-floor-without-hop', f'{floor}(80943,-1)==0'),
  ('no-floor-after-manual-seek', f'{floor}(44000,83943)==0'),
 ])
 with tempfile.TemporaryDirectory() as tmp:
  p=Path(tmp)/'PolicyProbe.java';checks=''.join('test("'+a+'",'+b+');' for a,b in rows)
  p.write_text('package com.pilipala.marcomovie; class PolicyProbe {static void test(String s,boolean v){if(!v)throw new AssertionError(s);System.out.println(s);} public static void main(String[] a){'+checks+'}}','utf8')
  cp=os.pathsep.join(map(str,[tmp,proj/'build/classes',proj/'tests/lib/json-20240303.jar',sdk]))
  subprocess.run(['javac','-encoding','UTF-8','-cp',cp,'-d',tmp,str(p)],check=True)
  z=subprocess.run(['java','-cp',cp,'com.pilipala.marcomovie.PolicyProbe'],capture_output=True,text=True)
  actual=z.stdout.splitlines();out[kind]={'expected':len(rows),'passed':len(actual),'names':actual,'exit':z.returncode}
  if z.returncode:print(z.stderr[-1300:])
p=root/'docs/client-upgrade/android-library/al14-evidence/passive-policy.json';p.write_text(json.dumps({'basis':'host JVM real compiled production pure methods; not native fault acceptance','results':out},indent=2),'utf8')
print({k:(v['passed'],v['expected']) for k,v in out.items()})
if any(v['passed']!=v['expected'] or v['exit'] for v in out.values()):raise SystemExit(1)
