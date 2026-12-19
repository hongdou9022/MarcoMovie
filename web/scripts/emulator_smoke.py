"""Boot disposable Android QA hardware profiles, never target a personal attached device.
Requires installed SDK emulator, avdmanager, system image and the locally built QA APK.
No user's AVDs are opened. Network radio is disabled before the tested APK is launched."""
from __future__ import annotations
import argparse, hashlib, json, os, shutil, socket, subprocess, time, uuid
from pathlib import Path
from xml.etree import ElementTree as ET

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--sdk",type=Path,required=True);p.add_argument("--apk",type=Path,required=True)
    p.add_argument("--qa",type=Path,required=True);p.add_argument("--kind",choices=("phone","pad","tv"),required=True)
    p.add_argument("--image",default="system-images;android-33;google_apis;x86_64");p.add_argument("--port",default=5584,type=int)
    a=p.parse_args();assert a.port>=5554 and a.port<=5682 and a.port%2==0
    qa=a.qa.resolve();qa.mkdir(exist_ok=True,parents=True)
    if a.kind=="tv" and "tv" not in a.image:raise SystemExit("Use an Android TV system image for the TV profile")
    sdk=a.sdk.resolve();apk=a.apk.resolve(strict=True)
    run=qa/("CloudTVQA_"+a.kind+"_"+uuid.uuid4().hex[:8]);run.mkdir();name=run.name
    avd=run/"avds";avd.mkdir();(run/'emu-home').mkdir();(run/'android-user').mkdir();env=dict(os.environ,ANDROID_SDK_ROOT=str(sdk),ANDROID_HOME=str(sdk),ANDROID_AVD_HOME=str(avd),ANDROID_USER_HOME=str(run/"android-user"),ANDROID_EMULATOR_HOME=str(run/"emu-home"))
    iswin=os.name=="nt";flags=getattr(subprocess,"CREATE_NO_WINDOW",0)
    avdm=sdk/"cmdline-tools/latest/bin"/("avdmanager.bat" if iswin else "avdmanager")
    adb=str(sdk/"platform-tools"/("adb.exe" if iswin else "adb"));emu=str(sdk/"emulator"/("emulator.exe" if iswin else "emulator"))
    def call(cmd,**kw):
        return subprocess.run([str(x) for x in cmd],env=env,creationflags=flags,check=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=kw.pop("timeout",45),**kw).stdout
    serial="emulator-"+str(a.port)
    if serial.encode() in call([adb,"devices"]):raise RuntimeError("Requested emulator serial already belongs to another device")
    for port in [a.port,a.port+1]:
        with socket.socket() as s:s.bind(("127.0.0.1",port))
    try:
        call([avdm,"create","avd","-n",name,"-k",a.image,"-p",run/"virtual","-d","pixel" if a.kind!="tv" else "tv_1080p"],input=b"no\n",timeout=80)
    except subprocess.CalledProcessError as e:
        raise RuntimeError(e.stdout.decode(errors="replace")[-1500:]) from None
    profile=run/"virtual"/"config.ini";dims={"phone":(720,1280,300),"pad":(1200,1920,220),"tv":(1280,720,213)}[a.kind]
    settings={"hw.lcd.width":dims[0],"hw.lcd.height":dims[1],"hw.lcd.density":dims[2],"hw.ramSize":2048,"hw.gpu.enabled":"yes","disk.dataPartition.size":"3G","showDeviceFrame":"no"}
    old=profile.read_text("utf-8");profile.write_text("\n".join(x for x in old.splitlines() if x.partition("=")[0].strip() not in settings)+"\n"+"".join(f"{k}={v}\n" for k,v in settings.items()),"utf-8")
    out=run/"emulator.log";withlog=out.open("wb")
    process=subprocess.Popen([emu,"-avd",name,"-port",str(a.port),"-no-window","-no-audio","-no-snapshot","-no-boot-anim","-gpu","swiftshader_indirect","-http-proxy","http://127.0.0.1:9","-dns-server","127.0.0.1"],env=env,creationflags=flags,stdout=withlog,stderr=subprocess.STDOUT)
    def device(*args,timeout=35):return call([adb,"-s",serial,*args],timeout=timeout)
    try:
        deadline=time.monotonic()+240
        while time.monotonic()<deadline:
            if process.poll() is not None:
                with out.open('rb') as f:
                    f.seek(max(0,out.stat().st_size-1600));tail=f.read(1600).decode(errors='replace')
                raise RuntimeError('Emulator exited: '+tail)
            try:
                if device("shell","getprop","sys.boot_completed",timeout=5).strip()==b"1":break
            except (subprocess.SubprocessError,OSError):pass
            time.sleep(2)
        else:raise RuntimeError("Boot did not complete")
        if device("emu","avd","name").splitlines()[0].decode().strip()!=name:raise RuntimeError("Emulator identity mismatch")
        timeout=time.monotonic()+35
        while time.monotonic()<timeout:
            try:
                if b'package:' in device('shell','pm','path','android',timeout=6):break
            except subprocess.SubprocessError:pass
            time.sleep(1)
        else:raise RuntimeError('Fresh package manager never became ready')
        # The explicit proxy and DNS are already loopback-only. Install before changing radio; never start the app until isolation is verified.
        pkg="com.pilipala.marcomovie"  # shared production ID, always isolated AVD
        try:install=device("install","--no-streaming",str(apk),timeout=120)
        except subprocess.CalledProcessError as exc:
            abis=device('shell','getprop','ro.product.cpu.abilist').decode().strip()
            raise RuntimeError('Fresh emulator ABI='+abis+'; '+exc.stdout.decode(errors='replace')[-500:]) from None
        if b"Success" not in install:raise RuntimeError(install.decode(errors="replace"))
        try:
            device('shell','cmd','connectivity','airplane-mode','enable');device('shell','svc','wifi','disable');device('shell','svc','data','disable')
        except subprocess.CalledProcessError as e:raise RuntimeError('QA radio setup: '+e.stdout.decode(errors='replace')[-400:]) from None
        if device('shell','settings','get','global','airplane_mode_on').strip()!=b'1':raise RuntimeError('Failed to isolate test radio')
        device('shell','input','keyevent','82')
        component=device("shell","cmd","package","resolve-activity","--brief",pkg).strip().splitlines()[-1].decode().strip()
        if not component.startswith(pkg+"/"):raise RuntimeError("App has no resolvable launcher: "+component)
        launched=device("shell","am","start","-W","-n",component).decode(errors="replace")
        if "Status: ok" not in launched:raise RuntimeError("Application did not report successful launch")
        time.sleep(5)
        active=device("shell","dumpsys","activity","activities").decode(errors="replace")
        if not any(pkg+"/" in x and ("mResumedActivity" in x or "topResumedActivity" in x) for x in active.splitlines()):raise RuntimeError("Tested app is not foreground after launch")
        pid=device("shell","pidof",pkg).strip().decode();assert pid.isdigit()
        (run/"home.png").write_bytes(device("exec-out","screencap","-p"))
        device("shell","uiautomator","dump","/sdcard/cloudtv_qa.xml")
        xml=device("shell","cat","/sdcard/cloudtv_qa.xml"); tree=ET.fromstring(xml)
        labels=list(dict.fromkeys(n.attrib["text"] for n in tree.iter("node") if n.attrib.get("text")))[:18]
        evidence=dict(kind=a.kind,api=device("shell","getprop","ro.build.version.sdk").decode().strip(),shape=dims,sha256=hashlib.file_digest(apk.open("rb"),"sha256").hexdigest(),foreground=True,airplane=True,visibleLabels=labels,screen="home.png",devicePlaybackVerified=False)
        (run/"result.json").write_text(json.dumps(evidence,ensure_ascii=False,indent=2),"utf-8");print(json.dumps(evidence,ensure_ascii=True))
    finally:
        if process.poll() is None:
            try:
                if device("emu","avd","name",timeout=4).splitlines()[0].decode().strip()==name:device("emu","kill",timeout=5)
            except Exception:pass
            try:process.wait(8)
            except subprocess.TimeoutExpired:process.terminate();process.wait(8)
        withlog.close()
if __name__=="__main__":main()
