"""Build and check the isolated CT-135 switch instrumentation. No service, signing or device access."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_api23_callback_checks import check_jar

QA = Path(__file__).resolve().parent / "diagnostics/ct135switch"
BUILD = ROOT / "android-tv/build"
JDK = resolve_jdk_bin()


def run(*args):
    subprocess.run(list(map(str, args)), check=True, timeout=120)


def compile_java(out, deps, sources):
    out.mkdir()
    run(JDK / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8", "-proc:none",
        "-cp", os.pathsep.join(map(str, deps)), "-d", out, *sources)


def package(work, probe, deps, apk):
    tools = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"])
    android = deps[-1]
    manifest = work / "AndroidManifest.xml"
    manifest.write_text("""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
        package="local.ct135switch.probe">
        <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
        <application android:allowBackup="false"/>
        <instrumentation android:name="com.cloud.movie.tv.Ct135SwitchProbe"
                         android:targetPackage="local.ct139.tv"/>
    </manifest>""", encoding="utf-8")
    cp = [arg for dep in deps[:-1] for arg in ("--classpath", dep)]
    run(JDK / ("java" + SUFFIX), "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8",
        "--min-api", "23", "--lib", android, *cp, "--output", work, *sorted(probe.rglob("*.class")))
    dex = work / "classes.dex"
    dump = subprocess.check_output([tools / ("dexdump" + SUFFIX), "-f", dex], timeout=30)
    names = re.findall(rb"Class descriptor\s*:\s*'L([^']+);'", dump)
    prefix = b"com/cloud/movie/tv/"
    if prefix + b"Ct135SwitchProbe" not in names or prefix + b"SwitchFixture" not in names or any(
            not n.startswith((prefix + b"Ct135SwitchProbe", prefix + b"SwitchFixture")) for n in names):
        raise RuntimeError("DEX must contain only the standalone instrumentation and its fixture")
    raw = work / "raw.apk"
    run(tools / ("aapt2" + SUFFIX), "link", "-I", android, "--manifest", manifest, "-o", raw)
    with zipfile.ZipFile(raw, "a") as output:
        output.write(dex, "classes.dex", zipfile.ZIP_DEFLATED)
    align = tools / ("zipalign" + SUFFIX)
    aligned = work / "aligned.apk"
    run(align, "4", raw, aligned)
    run(align, "-c", "4", aligned)
    with zipfile.ZipFile(aligned) as output:
        if output.testzip() is not None or output.read("classes.dex") != dex.read_bytes():
            raise RuntimeError("damaged APK")
    data = aligned.read_bytes()
    if apk:
        apk.parent.mkdir(parents=True, exist_ok=True)
        with apk.open("xb") as stream:
            stream.write(data)
    print("PASS unsigned local.ct135switch.probe -> local.ct139.tv", apk or "(temporary)",
          "SHA256=" + hashlib.sha256(data).hexdigest())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    options = parser.add_mutually_exclusive_group()
    options.add_argument("--host-only", action="store_true", help="compile and run without D8 or packaging")
    options.add_argument("--apk", type=Path, help="new .apk under android-tv/build to keep for local signing")
    args = parser.parse_args()
    apk = args.apk.resolve() if args.apk else None
    if apk and (not apk.is_relative_to(BUILD.resolve()) or apk.exists() or apk.suffix != ".apk"):
        parser.error("use a NEW .apk path under android-tv/build")
    BUILD.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="ct135switch-") as tmp:
        work = Path(tmp)
        product, stubs, json_jar, *jars = compile_real_android_sources(work / "product", work, [])
        probe = work / "probe"
        compile_java(probe, [product, *jars], sorted(QA.glob("*.java")))
        archive = work / "checks.jar"
        with zipfile.ZipFile(archive, "w") as jar:
            for folder in (product, probe):
                for file in folder.rglob("*.class"):
                    jar.write(file, file.relative_to(folder).as_posix())
        check_jar(archive)
        host = work / "host"
        deps = [probe, product, stubs, json_jar, *jars]
        compile_java(host, deps, [QA / "host/SwitchChecks.java"])
        run(JDK / ("java" + SUFFIX), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [host, *deps])),
            "com.cloud.movie.tv.SwitchChecks")
        if not args.host_only:
            package(work, probe, [product, *jars], apk)


if __name__ == "__main__":
    main()
