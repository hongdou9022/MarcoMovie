"""Offline CT-127 simulations and standalone instrumentation compile. Never install or start a service."""
import argparse
import hashlib
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import zipfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_api23_callback_checks import check_jar

QA = Path(__file__).resolve().parent / "diagnostics/ct127"
BUILD = ROOT / "android-tv/build"
JDK = resolve_jdk_bin()
STUBS = {
    "android/content/Context": """package android.content;
public class Context { public Context getApplicationContext() { return this; } }""",
    "android/net/Uri": """package android.net;
public final class Uri {
    private final java.net.URI value;
    private Uri(String s) { value = java.net.URI.create(s); }
    public static Uri parse(String s) { return new Uri(s); }
    public static final Uri EMPTY = parse("");
    public String getHost() { return value.getHost(); }
    public String getPath() { return value.getPath(); }
    public String getScheme() { return value.getScheme(); }
    public String toString() { return value.toString(); }
}""",
    "android/os/SystemClock": """package android.os;
public final class SystemClock {
    public static long now;
    public static long uptimeMillis() { return now; }
    public static long elapsedRealtime() { return now; }
}""",
    "android/os/Bundle": """package android.os;
public class Bundle { public static final Bundle EMPTY = new Bundle(); }""",
    "android/os/Build": """package android.os;
public final class Build {
    public static final String DEVICE="test", MANUFACTURER="test", MODEL="test";
    public static class VERSION { public static int SDK_INT=23; }
}""",
    "android/text/TextUtils": """package android.text;
public class TextUtils {
    public static boolean isEmpty(CharSequence s) { return s == null || s.length() == 0; }
}""",
    "android/util/Log": """package android.util;
public class Log { public static int w(String tag,String message) { return 0; } }""",
    "android/util/Pair": """package android.util;
public class Pair<F,S> {
    public final F first;
    public final S second;
    public Pair(F f,S s){ first=f; second=s; }
    public static <F,S> Pair<F,S> create(F f,S s){ return new Pair<>(f,s); }
}""",
}


def mp4():
    """One AVC sample with a four-byte NAL length. Parser input only, no decoder required."""
    def words(*values):
        return struct.pack(">" + "I" * len(values), *values)

    def box(tag, data):
        return words(len(data) + 8) + tag.encode("ascii") + data

    def full(tag, *values):
        return box(tag, words(0, *values))

    ftyp = box("ftyp", b"isom" + words(0) + b"isomavc1")
    avcc = box("avcC", bytes.fromhex("0142001effe000"))
    avc = box("avc1", bytes(24) + words(160 << 16 | 90) + bytes(50) + avcc)

    def movie(offset):
        table = box("stbl", box("stsd", words(0, 1) + avc)
                    + full("stts", 1, 1, 1000) + full("stsc", 1, 1, 1, 1)
                    + full("stsz", 8, 1) + full("stco", 1, offset))
        media = box("mdia", full("mdhd", 0, 0, 1000, 1000, 0)
                    + box("hdlr", words(0, 0) + b"vide" + bytes(12)) + box("minf", table))
        track = box("trak", full("tkhd", 0, 0, 1, 0, 1000, *([0] * 15)) + media)
        return box("moov", full("mvhd", 0, 0, 1000, 1000) + track)

    offset = len(ftyp) + len(movie(0)) + 8
    return ftyp + movie(offset) + box("mdat", words(4, 0x65800000))


def run(*args):
    subprocess.run([str(arg) for arg in args], check=True, timeout=120)


def compile_java(out, deps, sources):
    out.mkdir(exist_ok=True)
    run(JDK / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8", "-proc:none",
        "-cp", os.pathsep.join(map(str, deps)), "-d", out, *sources)


def simulate(work, deps):
    src = work / "host-src"
    sources = []
    for name, content in STUBS.items():
        file = src / (name + ".java")
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(content, encoding="utf-8")
        sources.append(file)
    classes = work / "host"
    compile_java(classes, deps, [*sources, QA / "host/PlaybackChecks.java"])
    sample = work / "test.mp4"
    sample.write_bytes(mp4())
    run(JDK / ("java" + SUFFIX), "-cp", os.pathsep.join(map(str, [classes, *deps])),
        "com.cloud.movie.tv.PlaybackChecks", sample)


def package(work, probe, deps, target, apk):
    sdk = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"])
    android = deps[-1]
    manifest = work / "AndroidManifest.xml"
    probe_app = "local.ct127.probe" if target == "local.al14.tv" else target.removesuffix(".tv") + ".probe"
    manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
        package="{probe_app}">
        <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
        <application android:allowBackup="false"/>
        <instrumentation android:name="com.cloud.movie.tv.Ct127Probe" android:targetPackage="{target}"/>
    </manifest>""", encoding="utf-8")
    cp = [arg for dep in deps[:-1] for arg in ("--classpath", dep)]
    run(JDK / ("java" + SUFFIX), "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8",
        "--min-api", "23", "--lib", android, *cp, "--output", work, *sorted(probe.rglob("*.class")))
    dex = work / "classes.dex"
    dump = subprocess.check_output([sdk / ("dexdump" + SUFFIX), "-f", dex])
    assert all(name in dump for name in (b"Ct127Probe;", b"onAudioUnderrun", b"onEvents", b"LoopbackTrace;"))
    assert b"Class descriptor  : 'Lcom/cloud/movie/tv/MainActivity;" not in dump
    raw = work / "raw.apk"
    aapt = sdk / ("aapt2" + SUFFIX)
    run(aapt, "link", "-I", android, "--manifest", manifest, "-o", raw)
    with zipfile.ZipFile(raw, "a") as archive:
        archive.write(dex, "classes.dex", zipfile.ZIP_DEFLATED)
    align = sdk / ("zipalign" + SUFFIX)
    run(align, "4", raw, apk)
    run(align, "-c", "4", apk)
    with zipfile.ZipFile(apk) as archive:
        assert archive.testzip() is None and archive.read("classes.dex") == dex.read_bytes()
    print(f"PASS unsigned probe for {target} {apk.relative_to(ROOT)} SHA256={hashlib.sha256(apk.read_bytes()).hexdigest()}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", choices=["local.ct127.tv", "local.ct135.tv", "local.ct139.tv", "local.al14.tv"], default="local.ct127.tv")
    output = parser.add_mutually_exclusive_group()
    output.add_argument("--host-only", action="store_true",
                        help="compile and simulate without packaging an instrumentation APK")
    output.add_argument("--apk", type=Path, help="retain unsigned standalone probe at a NEW path under android-tv/build")
    args = parser.parse_args()
    BUILD.mkdir(exist_ok=True)
    if args.apk:
        apk = args.apk.resolve()
        if not apk.is_relative_to(BUILD.resolve()) or apk.exists() or apk.suffix != ".apk":
            parser.error("--apk must be a new .apk under this checkout's android-tv/build")
        apk.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="ct127-") as tmp:
        work = Path(tmp)
        product = work / "product"
        # Stubs and the host JSON library must not enter the instrumentation DEX.
        _, _, json_jar, *jars = compile_real_android_sources(product, work, [])
        probe = work / "probe"
        compile_java(probe, [product, *jars], sorted(QA.glob("*.java")))
        archive = work / "checks.jar"
        with zipfile.ZipFile(archive, "w") as jar:
            for folder in (product, probe):
                for file in folder.rglob("*.class"):
                    jar.write(file, file.relative_to(folder).as_posix())
        check_jar(archive)
        simulate(work, [probe, product, json_jar, *jars])
        if not args.host_only:
            package(work, probe, [product, *jars], args.target, apk if args.apk else work / "unsigned.apk")


if __name__ == "__main__":
    main()
