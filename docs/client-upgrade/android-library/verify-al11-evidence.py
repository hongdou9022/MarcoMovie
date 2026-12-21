"""Offline evidence consistency check; it cannot certify a real provider, OS 805 or physical TV."""
from pathlib import Path
import argparse, hashlib, json
parser=argparse.ArgumentParser()
parser.add_argument('--checkout',type=Path,help='Optionally re-hash the two original dist APKs in this checkout')
args=parser.parse_args()
p=Path(__file__).resolve().parent
j=json.loads((p/'al11-evidence.json').read_text(encoding='utf8'))
def check(cond,label):
    if not cond:raise SystemExit('MISSING / INCONSISTENT: '+label)
    print('OK',label)
def sha(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
    return h.hexdigest()
check(j['realWebsite']['beforeAfterSame'] and j['realWebsite']['observed']['sites']==20,'original website snapshots agree, 20 configured sources')
for k in ('mobile','tv'):
    x=j['endurance'][k];points=x['points']
    measured=sum(bool(r.get('same_pid')) and r.get('movie_rgb_delta',0)>1 and r.get('chromatic_pixels',0)>5000 for r in points)
    check([r.get('minute') for r in points]==list(range(61)) and x['elapsedSeconds']>=3600 and measured==x['samePidAndMotionSamples']==61,k+' 61 one-minute samples, motion + same foreground test-process identity')
    artifact=j['artifacts'][k];check(artifact['test_variant_dex_and_lib_identical'] and artifact['signature_verified'] and artifact['zipalign_ok'] and artifact['archive_ok'],k+' original package checks')
    if args.checkout:check(sha(args.checkout/artifact['path'])==artifact['sha256'],k+' supplied APK SHA-256')
h=j['handover']
check(h['anchor-from-phone']['cloudEpisode']=='ep-2' and h['anchor-from-tv']['cloudEpisode']=='ep-3','E01→E02→E03 moved the server history anchor')
check(h['anchor-from-tv']['episodes'][:2]==[['ep-1',12005,12005,True],['ep-2',35016,35016,True]],'E01/E02 completion is independent')
check(h['anchor-late-phone']['episodes'][-1][1]<h['anchor-confirmed-tv']['episodes'][-1][1]<h['anchor-late-phone']['episodes'][-1][1]+10000 and len(h['anchor-confirmed-tv']['sources'])==2,'TV resumed after phone advanced during confirmation, same media/two approved sources')
a,b,c=(h[k] for k in ('same-phone-initial','same-tv-advance','same-phone-confirmed'))
check(all(v['cloudEpisode']=='ep-1' for v in (a,b,c)) and 0<a['episodes'][0][1]<b['episodes'][0][1]<c['episodes'][0][1] and c['sources']==['149','249'],'final mobile confirmed actively advanced TV progress in same episode')
t=j['extraTvOffline']
check(t['tv-offline-peer']['episodes'][-1][1]==t['tv-offline-after']['episodes'][-1][1]==20833 and t['localHistoryAfterRestartSeconds']==86,'TV adopts explicit phone rewind after offline restart, not max position')
check(len(j['finalTVEpisodeFocusLoops'])==20 and all(x['pass'] and x['samePID'] for x in j['finalTVEpisodeFocusLoops']),'TV episode dialog restores actual focus in all 20 cycles')
check(len(j['mobileReorder'])==len(j['tvReorder'])==10 and all(r['selectedSlot']==r['expectedSlot'] for r in j['mobileReorder']) and all(r['ok'] for r in j['tvReorder']),'10 line switches per client')
check(j['mobileMissingPoster']['before']['HTTP404']==20 and j['mobileMissingPoster']['after']['HTTP404']==0,'definitive missing poster: same ten switches, 20 additional HTTP 404s became zero')
tests=j['testMatrix']['scripts'];bad=[(r[0],r[1]) for r in tests if r[2]]
check(bad==[('tv','run_local_proxy_checks.py')],'legacy LAN-import expectation is explicitly red; no other script failed')
check(j['originalTvInstallDigestChecked'] and j['testCleanup']['tempPrivateFilesRemoved'] and j['testCleanup']['original8787Healthy'] and j['testCleanup']['testListenersStopped'],'final original TV hash, original service and cleanup')
print('Documented simulator evidence is internally consistent. This is not physical-TV or real-provider acceptance.')
