"""Opt-in CT-69 offscreen replay. Only installs a new, test-only self-instrumenting APK."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import secrets
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from android_compile_support import ROOT, compile_real_android_sources, ensure_android_jar, resolve_jdk_bin
from java_dependencies import ensure_json_jar

TESTS = Path(__file__).resolve().parent
BASE = "d59a616706bbd0901e2dbb02373fcc87acbd8919"
PROBE = "com.cloud.movie.DanmuProbe"


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def build(work, classes, package, baseline):
    sdk = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"])
    jdk, platform = resolve_jdk_bin(), ensure_android_jar()

    def run(*args, env=None):
        subprocess.run(args, cwd=work, env=env, check=True, timeout=120)

    # Compare only the changed mobile classes against the exact same fixture.
    overlay = work / "previous"
    if baseline:
        overlay.mkdir()
        for name in ("DanmuSegmentCache", "MobileDanmuTencent", "MobileDanmuProvider", "DanmakuView"):
            path = f"android-mobile/src/main/java/com/cloud/movie/{name}.java"
            (overlay / (name + ".java")).write_bytes(
                subprocess.check_output(["git", "show", f"{BASE}:{path}"], cwd=ROOT))
        run(jdk / "javac", "-encoding", "UTF-8", "--release", "8", "-cp",
            os.pathsep.join(map(str, (classes[0], ensure_json_jar(), platform))),
            "-d", overlay, *overlay.glob("*.java"))
    with ZipFile(work / "probe.jar", "w") as jar:
        for file in (classes[0] / "com/cloud/movie").glob("*.class"):
            if file.name.startswith(("Danmu", "Danmaku", "MobileDanmu")):
                name = file.relative_to(classes[0])
                jar.write(overlay / name if (overlay / name).is_file() else file, name)
    run(jdk / "java", "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "28",
        "--lib", platform, "--output", work, "probe.jar")
    (work / "AndroidManifest.xml").write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
        package="{package}" android:versionCode="1">
        <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="35"/>
        <application android:testOnly="true" android:allowBackup="false"/>
        <instrumentation android:name="{PROBE}" android:targetPackage="{package}"/>
    </manifest>''', encoding="utf8")
    run(sdk / "aapt2", "link", "--manifest", "AndroidManifest.xml", "-I", platform, "-o", "unsigned.apk")
    with ZipFile(work / "unsigned.apk", "a") as apk:
        apk.write(work / "classes.dex", "classes.dex")
    run(sdk / "zipalign", "4", "unsigned.apk", "aligned.apk")
    env = dict(os.environ, CT69_PASS=secrets.token_hex(24))
    run(jdk / "keytool", "-genkeypair", "-alias", "probe", "-keystore", "test.p12",
        "-storepass:env", "CT69_PASS", "-keyalg", "RSA", "-validity", "2",
        "-dname", "CN=Temporary CT69", env=env)
    run(jdk / "java", "-jar", sdk / "lib/apksigner.jar", "sign", "--ks", "test.p12",
        "--ks-pass", "env:CT69_PASS", "--out", "probe.apk", "aligned.apk", env=env)
    return work / "probe.apk"


def adb(*args):
    result = subprocess.run(["adb", "-s", "127.0.0.1:16448", *args], cwd=ROOT, capture_output=True, timeout=90)
    require(result.returncode == 0, "MuMu command failed: " + args[0])
    return result.stdout.decode("utf8", "replace").strip()


def home():
    focus = adb("shell", "dumpsys window | grep mCurrentFocus")
    require(" local.al14.mobile/com.cloud.movie.MainActivity}" in focus, "QA not in foreground")
    require('text="继续观看"' in adb("exec-out", "uiautomator", "dump", "/dev/tty"), "QA home not confirmed")


def replay(package, apk, baseline):
    require(re.fullmatch(r"local\.ct69\.mobile\.p[0-9a-f]{16}", package), "Unexpected probe package")
    home()
    require(not adb("shell", "pm", "list", "packages", "-u", package), "Package already exists")
    sha = hashlib.sha256(apk.read_bytes()).hexdigest()
    require("Success" in adb("install", "--streaming", "--no-incremental", "--user", "0",
                             "-R", "-t", str(apk)).splitlines(), "New installation failed")

    def owned():
        path = adb("shell", "pm", "path", package)
        require(re.fullmatch(r"package:/data/app/[\w.+=~/\-]+/base\.apk", path), "Unexpected APK path")
        require(adb("shell", "sha256sum", path[8:]).split()[0] == sha, "Probe changed")

    try:
        owned()
        home()
        out = adb("shell", "am", "instrument", "-w", package + "/" + PROBE)
        error = re.search(r"ct69_error=([A-Za-z0-9. \-]+)", out)
        require(not error, "Canvas probe failed " + (error[1] if error else ""))
        samples = re.findall(r"^INSTRUMENTATION_RESULT: ct69_([012])_([01])=([a-zA-Z0-9=. ]+)\r?$", out, re.M)
        require(len({(i, j) for i, j, _ in samples}) == 6 and "INSTRUMENTATION_CODE: -1" in out,
                "Incomplete Canvas probe")
        for run, index, data in sorted(samples):
            print(run, "cold" if index == "0" else "warm", data, flush=True)
            values = dict(field.split("=") for field in data.split())
            expected = ("3", "2") if index == "0" else ("0", "0")
            require((values["engine"], values["loads"]) == expected, "Unexpected cache traffic")
            if not baseline:
                require(values["scheduledMs"] == values["firstMs"] == values["emptyMs"] == "200",
                        "First frame or coverage changed")
    finally:
        owned()
        require(adb("uninstall", package) == "Success", "Temporary probe cleanup failed")
    home()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mumu2", action="store_true", required=True, help="Use assigned MuMu #2 only")
    parser.parse_args()
    build_dir = TESTS.parent / "build"
    build_dir.mkdir(exist_ok=True)
    with TemporaryDirectory(prefix="ct69-", dir=build_dir) as tmp:
        root = Path(tmp)
        compiled = compile_real_android_sources(root / "classes", root, [
            TESTS / "MobileDanmuCt46Checks.java", TESTS / "device/DanmuProbe.java"])
        for variant in ("baseline", "current"):
            folder = root / variant
            folder.mkdir()
            app_id = "local.ct69.mobile.p" + secrets.token_hex(8)
            print("CT69", variant, flush=True)
            baseline = variant == "baseline"
            replay(app_id, build(folder, compiled, app_id, baseline), baseline)
