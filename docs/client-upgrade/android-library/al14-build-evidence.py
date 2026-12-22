"""Collect independent original APK checks. No signing keys/credentials or personal device access."""
from pathlib import Path
import os,re,json,subprocess,hashlib,zipfile,sys,argparse
parser=argparse.ArgumentParser()
parser.add_argument('--label',choices=['edition','final','retest','terminal','date','source','stability','phase2','ct07b','ct07c','ct07tv','ct10-13'],required=True)
parser.add_argument('--kind',choices=['mobile','tv','both'],default='both')
parser.add_argument('--check',action='store_true',help='Compare with existing evidence without replacing it')
a=parser.parse_args()
if a.label in ('ct07b','ct07c') and a.kind!='mobile':
    parser.error('Use --kind mobile for ct07b or ct07c')
if a.label=='ct07tv' and a.kind!='tv':
    parser.error('Use --kind tv for ct07tv')
root=Path(__file__).resolve().parents[3];out=root/'docs/client-upgrade/android-library/al14-evidence'/('build-'+a.label+('' if a.kind=='both' else '-'+a.kind)+'.json')
sdk=Path(os.environ['ANDROID_HOME']);bt=Path(os.environ.get('MARCOMOVIE_BUILD_TOOLS',sdk/'build-tools/35.0.0'))
j=Path(os.environ.get('MARCOMOVIE_JDK',os.environ.get('JAVA_HOME','')))/'bin/java.exe'
def run(*args):return subprocess.check_output([str(x) for x in args],stderr=subprocess.STDOUT,timeout=120).decode('utf8','replace')
data={}
for kind,ver,vcode,abis in [('mobile','0.7.35','135',{'armeabi-v7a','arm64-v8a'}),('tv','0.7.26','138',{'armeabi-v7a'})]:
 if a.kind not in ('both',kind):continue
 apk=root/'dist'/('MarcoMovie-'+ver+'-android-'+kind+'.apk')
 signature=run(j,'-jar',bt/'lib/apksigner.jar','verify','--verbose','--print-certs',apk)
 checks=dict(re.findall(r'Verified using (v[123]) scheme[^:]*:\s*(true|false)',signature))
 assert all(checks.get('v'+str(n))=='true' for n in (1,2,3))
 cert=re.search('certificate SHA-256 digest:\\s*([a-fA-F0-9]+)',signature).group(1).lower()
 run(bt/'zipalign.exe','-c','4',apk);manifest=run(bt/'aapt.exe','dump','badging',apk)
 assert re.search("package: name='com.pilipala.marcomovie' versionCode='"+vcode+"' versionName='"+re.escape(ver)+"'",manifest)
 with zipfile.ZipFile(apk) as z:
  assert z.testzip() is None
  libs={f.split('/')[1] for f in z.namelist() if f.startswith('lib/') and f.endswith('.so')};assert libs==abis
 data[kind]={'package':'com.pilipala.marcomovie','edition':kind,'version':ver,'versionCode':int(vcode),'abis':sorted(libs),'path':str(apk.relative_to(root)),'sha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'bytes':apk.stat().st_size,'signature':checks,'certificateSha256':cert,'localDevelopment':True,'zipCrc':True,'zipalign4':True}
if a.check:
    if json.loads(out.read_text(encoding='utf8')) != data:
        raise ValueError('APK differs from recorded evidence')
else:
    out.write_bytes(json.dumps(data,indent=2).encode('utf8'))
print({k:v['sha256'][:12] for k,v in data.items()})
