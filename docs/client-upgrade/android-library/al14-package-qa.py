from pathlib import Path
import sys,subprocess,zipfile,os,getpass
D=Path(__file__).resolve().parents[3]/"build/al14-lab"
v=sys.argv[1]
assert v in ("tv","mobile")
root=Path("android-"+v)
b=root/"build"
a=D/v
a.mkdir(exist_ok=True, parents=True)
tool=Path(os.environ["ANDROID_HOME"])/"build-tools/35.0.0"
def run(*args):
 subprocess.run([str(t) for t in args],check=True)
s=(b/("AndroidManifest."+v+".xml")).read_text("utf8")
if 'android:networkSecurityConfig=' not in s:
 s=s.replace('<application ', '<application android:networkSecurityConfig="@xml/network_security_config" ')
from xml.etree import ElementTree
authority=ElementTree.fromstring(s).attrib["package"]+".updates"
if authority not in s:
    raise ValueError("missing updates provider")
s=s.replace(authority,'local.al14.'+v+'.updates')
(a/"AndroidManifest.xml").write_text(s,"utf8")
overlays=[]
for f in sorted(b.glob("dep-res-*.zip"),key=lambda x:int(x.stem.rsplit("-",1)[1])):
 overlays+=["-R",f]
platform = "MARCOMOVIE_TV_ANDROID_JAR" if v=="tv" else "MARCOMOVIE_ANDROID_JAR"
api = "android-36" if v=="tv" else "android-35"
android_jar = Path(os.environ.get(platform) or Path(os.environ["ANDROID_HOME"])/"platforms"/api/"android.jar")
run(tool/"aapt2.exe","link","-o",a/"res.apk","--manifest",a/"AndroidManifest.xml","--rename-manifest-package","local.al14."+v,"-I",android_jar,"--auto-add-overlay",*overlays,"-R",b/"resources.zip")
with zipfile.ZipFile(b/("unsigned-mobile.apk" if v=="mobile" else "unsigned.apk")) as z,zipfile.ZipFile(a/"res.apk") as res,zipfile.ZipFile(a/"unsigned.apk","w") as out:
 assert res.read("resources.arsc")==z.read("resources.arsc")
 for entry in z.infolist():
  n=entry.filename
  assert "platform" not in sys.argv, "native libraries cannot be omitted"
  data=z.read(n)
  if n=="AndroidManifest.xml":data=res.read(n)
  if n=="res/raw/isrg_root_x1.crt":data=(D/"ca.pem").read_bytes()
  out.writestr(entry,data)
run(tool/"zipalign.exe","-f","4",a/"unsigned.apk",a/"aligned.apk")
if not os.environ.get("AL14_QA_SIGN_PASSWORD"):
    # Reuse only the local SDK build environment already used to sign the development APK.
    # Do not access or generate any store/release key and do not wait for an interactive terminal in automation.
    sys.path.insert(0,str(Path(__file__).resolve().parents[3]/'scripts'))
    from android_build_common import ENV
    assert (root/'private/development.p12').is_file()
    os.environ["AL14_QA_SIGN_PASSWORD"]=ENV["MARCOMOVIE_KEY_PASSWORD"]
run("java","-jar",tool/"lib/apksigner.jar","sign","--ks",root/"private/development.p12","--ks-pass","env:AL14_QA_SIGN_PASSWORD","--out",a/"test.apk",a/"aligned.apk")
