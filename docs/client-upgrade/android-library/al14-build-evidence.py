"""Collect independent original APK checks. No signing keys/credentials or personal device access."""
from pathlib import Path
import os,re,json,subprocess,hashlib,zipfile,sys,argparse
parser=argparse.ArgumentParser();parser.add_argument('--label',choices=['edition','final','retest','terminal','date'],required=True);parser.add_argument('--kind',choices=['mobile','tv','both'],default='both');a=parser.parse_args()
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
out.write_text(json.dumps(data,indent=2),'utf8');print({k:v['sha256'][:12] for k,v in data.items()})
