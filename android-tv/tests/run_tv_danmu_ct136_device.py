"""Build and inspect the unsigned CT-136 instrumentation. Never sign, install or run a device."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_api23_callback_checks import check_jar

TESTS = Path(__file__).resolve().parent
QA = TESTS / "diagnostics/ct136"
SAMPLE = TESTS / "fixtures/ct136-tv.json"
BUILD = ROOT / "android-tv/build"
PACKAGE = "local.ct136.drawt"
TARGET = "local.al14.tv"
PROBE = "com.cloud.movie.tv.Ct136Draw"


def run(*args):
    subprocess.run(list(map(str, args)), check=True, timeout=120)


def compile_java(out, cp, *sources):
    out.mkdir()
    run(resolve_jdk_bin() / ("javac" + SUFFIX), "--release", 8, "-encoding", "UTF-8", "-proc:none",
        "-cp", os.pathsep.join(map(str, cp)), "-d", out, *sources)


def package(work, probe, deps, apk):
    sdk = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"])
    android = deps[-1]
    manifest = work / "AndroidManifest.xml"
    manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
        package="{PACKAGE}">
        <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
        <application android:allowBackup="false"/>
        <instrumentation android:name="{PROBE}" android:targetPackage="{TARGET}"/>
    </manifest>""", encoding="utf-8")
    cp = [arg for dep in deps[:-1] for arg in ("--classpath", dep)]
    run(resolve_jdk_bin() / ("java" + SUFFIX), "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8",
        "--min-api", 23, "--lib", android, *cp, "--output", work, *sorted(probe.rglob("*.class")))
    dex = work / "classes.dex"
    dump = subprocess.check_output([sdk / ("dexdump" + SUFFIX), "-f", dex], timeout=60)
    classes = re.findall(rb"Class descriptor\s*:\s*'([^']+)'", dump)
    if b"Lcom/cloud/movie/tv/Ct136Draw;" not in classes or not all(
            name.startswith((b"Lcom/cloud/movie/tv/Ct136Draw", b"Lcom/cloud/movie/tv/Ct136Data"))
            for name in classes):
        raise ValueError(f"Unexpected probe class list: {classes}")
    raw = work / "raw.apk"
    aapt = sdk / ("aapt2" + SUFFIX)
    run(aapt, "link", "-I", android, "--manifest", manifest, "-o", raw)
    with zipfile.ZipFile(raw, "a") as archive:
        archive.write(dex, "classes.dex", zipfile.ZIP_DEFLATED)
        archive.write(SAMPLE, "assets/" + SAMPLE.name, zipfile.ZIP_DEFLATED)
    align = sdk / ("zipalign" + SUFFIX)
    run(align, "4", raw, apk)
    run(align, "-c", "4", apk)
    with zipfile.ZipFile(apk) as archive:
        if archive.testzip() or archive.read("classes.dex") != dex.read_bytes() or (
                archive.read("assets/" + SAMPLE.name) != SAMPLE.read_bytes()):
            raise ValueError("APK contents mismatch")
    tree = subprocess.check_output([aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", apk], timeout=30)
    if not all(s.encode() in tree for s in (TARGET, PACKAGE, PROBE)) or b"uses-permission" in tree:
        raise ValueError("Unexpected instrumentation manifest")
    print(f"PASS unsigned probe {PACKAGE} -> {TARGET} {apk.relative_to(ROOT)} "
          f"SHA256={hashlib.sha256(apk.read_bytes()).hexdigest()}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    output = parser.add_mutually_exclusive_group()
    output.add_argument("--host-only", action="store_true", help="compile and test without creating an APK")
    output.add_argument("--apk", type=Path, help="retain unsigned probe at a NEW .apk under android-tv/build")
    args = parser.parse_args()
    BUILD.mkdir(exist_ok=True)
    if args.apk:
        apk = args.apk.resolve()
        if not apk.is_relative_to(BUILD.resolve()) or apk.exists() or apk.suffix != ".apk":
            parser.error("--apk must be a new .apk under this checkout's android-tv/build")
        apk.parent.mkdir(parents=True, exist_ok=True)

    for sample in json.loads(SAMPLE.read_text(encoding="utf-8")):
        if (set(sample) != {"label", "minuteMs", "valid", "rows"} or type(sample["minuteMs"]) is not int
                or len(sample["valid"]) != 2 or any(type(n) is not int for n in sample["valid"])
                or any(type(n) is not int for row in sample["rows"] for n in row)):
            raise ValueError("Unexpected fixture fields")
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="ct136-draw-") as tmp:
        work = Path(tmp)
        product, _, json_jar, *jars = compile_real_android_sources(work / "real", work, [])
        probe = work / "probe"
        compile_java(probe, [product, *jars], QA / "Ct136Data.java", QA / "Ct136Draw.java")
        archive = work / "checks.jar"
        with zipfile.ZipFile(archive, "w") as jar:
            for folder in (product, probe):
                for file in folder.rglob("*.class"):
                    jar.write(file, file.relative_to(folder).as_posix())
        check_jar(archive)
        host = work / "host"
        compile_java(host, [probe, product, json_jar], QA / "host/Ct136Host.java")
        run(resolve_jdk_bin() / ("java" + SUFFIX), "-Dfile.encoding=UTF-8", "-cp",
            os.pathsep.join(map(str, [host, probe, product, json_jar])), "com.cloud.movie.tv.Ct136Host", SAMPLE)
        if not args.host_only:
            package(work, probe, [product, *jars], apk if args.apk else work / "unsigned.apk")


if __name__ == "__main__":
    main()
