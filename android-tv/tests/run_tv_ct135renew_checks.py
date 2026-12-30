"""Build and check the isolated CT-135 renewal instrumentation using ephemeral loopback only. No signing or device access."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from android_compile_support import DEPENDENCY_MANIFESTS, ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_api23_callback_checks import check_jar
from ct135renew_origin import fixture, running
from java_dependencies import JAVA_DEPENDENCIES_DIR

QA = Path(__file__).resolve().parent / "diagnostics/ct135renew"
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
        package="local.ct135renew.probe">
        <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
        <application android:allowBackup="false"/>
        <instrumentation android:name="com.cloud.movie.tv.Ct135RenewProbe"
                         android:targetPackage="local.ct139.tv"/>
    </manifest>""", encoding="utf-8")
    cp = [arg for dep in deps[:-1] for arg in ("--classpath", dep)]
    run(JDK / ("java" + SUFFIX), "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8",
        "--min-api", "23", "--lib", android, *cp, "--output", work, *sorted(probe.rglob("*.class")))
    dex = work / "classes.dex"
    dump = subprocess.check_output([tools / ("dexdump" + SUFFIX), "-f", dex], timeout=30)
    names = re.findall(rb"Class descriptor\s*:\s*'L([^']+);'", dump)
    prefix = b"com/cloud/movie/tv/"
    if prefix + b"Ct135RenewProbe" not in names or prefix + b"RenewFixture" not in names or any(
            not n.startswith((prefix + b"Ct135RenewProbe", prefix + b"RenewFixture")) for n in names):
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
    print("PASS unsigned local.ct135renew.probe -> local.ct139.tv", apk or "(temporary)",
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
    # The shared compiler can fetch missing files. Require a prepared local tree here.
    for manifest in DEPENDENCY_MANIFESTS:
        for item in json.loads(manifest.read_text(encoding="utf-8")):
            if item.get("java_classes", True) and not (JAVA_DEPENDENCIES_DIR / item["url"].split("/")[-1]).is_file():
                parser.error("missing cached dependency " + item["name"])
    for path in [os.environ.get("MARCOMOVIE_JSON_JAR") or ROOT / "android-tv/tests/lib/json-20240303.jar",
                 os.environ.get("MARCOMOVIE_TV_ANDROID_JAR") or ""]:
        if not Path(path).is_file():
            parser.error("prepare local JSON jar and MARCOMOVIE_TV_ANDROID_JAR before running")
    if "-XX:ActiveProcessorCount=2" not in os.environ.get("JAVA_TOOL_OPTIONS", "").split():
        os.environ["JAVA_TOOL_OPTIONS"] = os.environ.get("JAVA_TOOL_OPTIONS", "") + " -XX:ActiveProcessorCount=2"
    BUILD.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="ct135renew-") as tmp:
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
        compile_java(host, deps, [QA / "host/RenewChecks.java"])
        media = fixture(work)
        for status in (403, 404):
            with running(media, "abcd1234", status) as origin:
                run(JDK / ("java" + SUFFIX), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [host, *deps])),
                    "com.cloud.movie.tv.RenewChecks", "abcd1234", status, origin.server_port)
        if not args.host_only:
            package(work, probe, [product, *jars], apk)


if __name__ == "__main__":
    main()
