from pathlib import Path
import hashlib,zipfile,subprocess,json,os,re,sys
from tempfile import TemporaryDirectory
import argparse
args=argparse.ArgumentParser()
args.add_argument('--replace-owned',action='store_true');args.add_argument('--kind',choices=['mobile','tv','both'],default='both')
args.add_argument('--phase',choices=['baseline','s3','l2','s4','final','joint','endurance','terminal','terminal-retry'],default=None)
args.add_argument('--prior',choices=['baseline','s3','l2','s4','final','joint','endurance','terminal'],default='baseline')
args.add_argument('--keep-qa-data',action='store_true');a=args.parse_args()
replace_owned=a.replace_owned
phase=a.phase or ('s3' if replace_owned else 'baseline')
def report(label):
 return evidence/('device-installs'+('' if label=='baseline' else '-'+label)+'.json')

evidence=Path("docs/client-upgrade/android-library/al14-evidence")
base=Path('build/al14-lab');adb=Path(os.environ['ANDROID_HOME'])/'platform-tools/adb.exe';aapt=Path(os.environ['ANDROID_HOME'])/'build-tools/35.0.0/aapt.exe'
def run(*a):return subprocess.check_output([str(x) for x in a],stderr=subprocess.STDOUT).decode('utf8','replace')
def contents(p):
 with zipfile.ZipFile(p) as z:return {n:hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist() if re.fullmatch(r'classes(?:\d+)?\.dex',n) or n.startswith('lib/') and n.endswith('.so')}
out=report(phase)
res=json.loads(out.read_text('utf8')) if out.is_file() else {}
for kind,dev,v in [('mobile','127.0.0.1:16384','0.7.35'),('tv','emulator-5580','0.7.26')]:
 if a.kind not in ('both',kind):continue
 assert kind not in res, 'Already recorded this phase/device. Use a new phase rather than replacing evidence.'
 q=base/kind/'test.apk';orig=Path('dist')/f'MarcoMovie-{v}-android-{kind}.apk';pkg='local.al14.'+kind
 if phase in ('final','joint','endurance') and (base/'settings-r1-signed').is_dir():
  frozen=base/'settings-r1-signed';orig=frozen/(kind+'-formal.apk');q=frozen/(kind+'-qa.apk')
  pin=json.loads((evidence/'build-retest.json').read_text('utf8'))[kind]['sha256']
  assert hashlib.sha256(orig.read_bytes()).hexdigest()==pin, 'Signed observation candidate changed; refuse'
 assert "package: name='"+pkg+"'" in run(aapt,'dump','badging',q)
 blobs=contents(orig);assert blobs==contents(q) and len(blobs)>20
 def shell(*args):return run(adb,'-s',dev,'shell',*args).strip()
 personal=shell('pm','path','com.pilipala.marcomovie');assert personal.startswith('package:')
 existing='package:'+pkg in shell('pm','list','packages',pkg).splitlines()
 if existing:
  assert replace_owned, 'Refusing prior QA package without explicit --replace-owned'
  prior=json.loads(report(a.prior).read_text('utf8'))[kind]
  assert pkg==prior['package'] and pkg in ['local.al14.tv','local.al14.mobile']
  remote=shell('pm','path',pkg).removeprefix('package:')
  assert remote.startswith('/data/app/') and remote.endswith('/base.apk')
  with TemporaryDirectory() as tmp:
   pulled=Path(tmp)/'installed.apk';run(adb,'-s',dev,'pull',remote,pulled)
   assert hashlib.sha256(pulled.read_bytes()).hexdigest()==prior['qaSha256'],'Refusing to replace unknown APK'
  if not a.keep_qa_data:assert 'Success' in run(adb,'-s',dev,'shell','pm','clear',pkg)
 else:assert not replace_owned,'Expected prior AL14 QA package missing'
 assert 'Success' in run(adb,'-s',dev,'install',*(['-r'] if existing else []),q)
 assert personal==shell('pm','path','com.pilipala.marcomovie')
 shell('am','start','-n',pkg+'/com.pilipala.marcomovie.MainActivity')
 res[kind]=dict(package=pkg,productionPackageUnchanged=True,verifiedPayloads=len(blobs),releaseSha256=hashlib.sha256(orig.read_bytes()).hexdigest(),qaSha256=hashlib.sha256(q.read_bytes()).hexdigest(),deviceABIs=shell('getprop','ro.product.cpu.abilist'),version=v,actualInstall=True)
 out.write_text(json.dumps(res,indent=2),encoding='utf8')
print({k:(v['verifiedPayloads'],v['actualInstall']) for k,v in res.items()})
