"""Build the CT-38 HLS instrumentation APKs, never install or launch a target."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
OUT = ROOT / "build" / "ct38" / "probe-out"
EDITIONS = ("mobile", "tv")

# The shared helper may load a signing properties file on import. Only use the
# existing local development keystore and avoid importing release credentials.
if (os.environ.get("MARCOMOVIE_RELEASE") == "1"
        or os.environ.get("MARCOMOVIE_SIGNING_PROPERTIES")
        or os.environ.get("MARCOMOVIE_SIGNING_KEY")):
    raise SystemExit("Use a development build environment without release signing settings.")
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / "scripts"))
from android_build_common import ANDROID, ENV, JDK, RELEASE_SIGNER_SHA256, SDK, exe


def run(*args):
    return subprocess.run(
        list(map(str, args)), cwd=OUT, env=ENV, check=True,
        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
    ).stdout


def signature(apk):
    info = run(exe(JDK / "bin", "java"), "-jar", SDK / "lib/apksigner.jar",
               "verify", "--print-certs", apk)
    certs = re.findall(rb"certificate SHA-256 digest: ([A-Fa-f0-9]{64})", info)
    if len(certs) != 1 or certs[0].decode().lower() == RELEASE_SIGNER_SHA256.lower():
        raise ValueError("Expected a single local development signer")
    return certs[0]


def synthetic_video(ffmpeg, ts, flipped):
    filters = ["-vf", "hflip,negate"] if flipped else []
    run(ffmpeg, "-nostdin", "-v", "error", "-f", "lavfi", "-i",
        "testsrc2=size=320x180:rate=24", *filters, "-t", "6",
        "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "veryfast",
        "-crf", "18", "-g", "24", "-bf", "0", "-an", "-f", "mpegts", "-muxdelay", "0", ts)
    data = ts.read_bytes()
    if len(data) < 8192 or len(data) % 188 or set(data[::188]) != {0x47}:
        raise ValueError("Invalid generated MPEG-TS stream")
    return data


def build(edition, qa_root, assets):
    target = qa_root / edition / "test.apk"
    package = "local.al14." + edition
    namespace = "com.cloud.movie" + (".tv" if edition == "tv" else "")
    module = ROOT / ("android-" + edition)
    key = module / "private" / "development.p12"
    classes = module / "build" / "classes"
    # The probe targets the same APIs on either device, regardless of the TV app's compile SDK.
    android = ANDROID
    for path in (key, android, target, classes / namespace.replace(".", "/") / "MoviePlayer.class"):
        if not path.is_file():
            raise FileNotFoundError(path)
    details = run(exe(SDK, "aapt2"), "dump", "badging", target)
    if b"package: name='" + package.encode() + b"'" not in details:
        raise ValueError(f"Expected the isolated {package} app")
    expected = signature(target)

    with tempfile.TemporaryDirectory(dir=OUT) as scratch:
        tmp = Path(scratch)
        manifest = tmp / "AndroidManifest.xml"
        manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="local.ct38.{edition}.probe" android:versionCode="1" android:versionName="1">
    <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
    <application android:allowBackup="false" android:label="CT38 {edition} QA"/>
    <instrumentation android:name="{namespace}.Ct38HlsProbe" android:targetPackage="{package}"
        android:functionalTest="true"/>
</manifest>""", encoding="utf-8")
        source = tmp / "Ct38HlsProbe.java"
        template = (HERE / source.name).read_text(encoding="utf-8")
        source.write_text(template.replace("package com.cloud.movie;", f"package {namespace};")
                          .replace("local.al14.mobile", package), encoding="utf-8")
        cp = os.pathsep.join(map(str, [
            android, classes, *sorted((module / "build/aar").glob("*/classes.jar")),
            *sorted((ROOT / "tools/java-dependencies").glob("*.jar")),
        ]))
        run(exe(JDK / "bin", "javac"), "-proc:none", "-encoding", "UTF-8",
            "--release", "8", "-cp", cp, "-d", tmp, source)
        java = exe(JDK / "bin", "java")
        run(java, "-cp", SDK / "lib/d8.jar", "com.android.tools.r8.D8",
            "--min-api", "23", "--lib", android, "--classpath", classes,
            "--output", tmp, *sorted(tmp.rglob("*.class")))
        binary = tmp / "binary.apk"
        run(exe(SDK, "aapt2"), "link", "-I", android, "--manifest", manifest, "-o", binary)
        with zipfile.ZipFile(binary, "a") as archive:
            for name, data in assets.items():
                archive.writestr("assets/" + name, data, zipfile.ZIP_STORED)
            archive.write(tmp / "classes.dex", "classes.dex", zipfile.ZIP_DEFLATED)
        aligned, signed = tmp / "aligned.apk", tmp / "signed.apk"
        run(exe(SDK, "zipalign"), "-f", "4", binary, aligned)
        run(java, "-jar", SDK / "lib/apksigner.jar", "sign", "--ks", key,
            "--ks-pass", "env:MARCOMOVIE_STORE_PASSWORD", "--key-pass", "env:MARCOMOVIE_KEY_PASSWORD",
            "--v4-signing-enabled", "false", "--out", signed, aligned)
        if signature(signed) != expected:
            raise ValueError(f"Probe signature does not match {package}")
        run(exe(SDK, "zipalign"), "-c", "4", signed)
        with zipfile.ZipFile(signed) as archive:
            if archive.testzip() is not None or any(
                    archive.read("assets/" + name) != data for name, data in assets.items()):
                raise ValueError("Corrupt probe APK")
        apk = OUT / f"{edition}-probe.apk"
        signed.replace(apk)
        print(f"PASS {package} signature and alignment   {apk.relative_to(ROOT)}   "
              f"{hashlib.sha256(apk.read_bytes()).hexdigest()}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--edition", choices=(*EDITIONS, "both"), default="both")
    parser.add_argument("--ffmpeg", default=os.environ.get("FFMPEG", "ffmpeg"),
                        help="FFmpeg executable with lavfi and libx264")
    parser.add_argument("--qa-root", type=Path, default=ROOT / "build/al14-lab",
                        help="Root with mobile/test.apk and/or tv/test.apk")
    args = parser.parse_args()
    ffmpeg = shutil.which(args.ffmpeg)
    if not ffmpeg:
        parser.error("FFmpeg not found. Provide --ffmpeg or set FFMPEG.")
    if not exe(JDK / "bin", "javac").is_file() or not exe(SDK, "aapt2").is_file():
        parser.error("Set MARCOMOVIE_JDK or JAVA_HOME, and MARCOMOVIE_BUILD_TOOLS.")
    OUT.mkdir(parents=True, exist_ok=True)
    marker = OUT / ".gitignore"
    if not marker.exists():
        marker.write_text("*\n", encoding="utf-8")
    with tempfile.TemporaryDirectory(dir=OUT) as scratch:
        tmp = Path(scratch)
        assets = {
            "test.ts": synthetic_video(Path(ffmpeg).resolve(), tmp / "test.ts", False),
            "first.ts": synthetic_video(Path(ffmpeg).resolve(), tmp / "first.ts", True),
        }
        if assets["first.ts"] == assets["test.ts"]:
            raise ValueError("Expected two distinct segments")
        for edition in EDITIONS if args.edition == "both" else (args.edition,):
            build(edition, args.qa_root.resolve(), assets)


if __name__ == "__main__":
    main()
