"""Offline CT-138 history probe builder and two-process am instrument -w -r receipt check."""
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
TESTS = HERE.parents[1]
BUILD = TESTS.parent / "build"
PACKAGE, TARGET = "local.ct138history.probe", "local.ct139.mobile"
ENTRY = "com.cloud.movie.History138"


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def build(args):
    sys.path.insert(0, str(TESTS))
    import android_compile_support as support

    def offline(event, _):
        if event in {"urllib.Request", "socket.connect"}:
            raise RuntimeError("use cached Android dependencies only")

    sys.addaudithook(offline)
    jdk, suffix = support.resolve_jdk_bin(), support.SUFFIX
    sdk = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"]).resolve()
    android = Path(os.environ["MARCOMOVIE_ANDROID_JAR"]).resolve()
    require(android.is_file() and args.apk.suffix == ".apk", "cached SDK and .apk required")
    destination = args.apk.resolve()
    require(destination.is_relative_to(BUILD.resolve()) and not destination.exists()
            and not args.apk.is_symlink(), "use a NEW .apk path under android-mobile/build")
    BUILD.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="ct138-history-") as tmp:
        work = Path(tmp)

        def run(*cmd, read=False):
            proc = subprocess.run(cmd, check=True, cwd=work, timeout=180, stdout=subprocess.PIPE if read else None)
            if read:
                return proc.stdout.decode("utf8", "replace")

        classes = args.classes.resolve() if args.classes else work / "app"
        if not args.classes:
            if args.deps:
                support.JAVA_DEPENDENCIES_DIR = args.deps.resolve()
            support.compile_real_android_sources(classes, work, [])
        store = classes / "com/cloud/movie/WatchHistory$Persistence.class"
        require(b"flushPlaybackBoundary" in store.read_bytes(), "compile against the CT-138 mobile fix")
        probe = work / "probe"
        probe.mkdir()
        run(jdk / ("javac" + suffix), "-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options",
            "-cp", os.pathsep.join(map(str, (android, classes))), "-d", probe, HERE / "History138.java")
        with zipfile.ZipFile(work / "probe.jar", "w") as jar:
            for item in sorted(probe.rglob("*.class")):
                jar.write(item, item.relative_to(probe).as_posix())
        run(jdk / ("java" + suffix), "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "28",
            "--lib", android, "--classpath", classes, "--output", work, "probe.jar")

        (work / "AndroidManifest.xml").write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="{PACKAGE}" android:versionCode="1">
            <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="28"/>
            <application android:testOnly="true" android:allowBackup="false"/>
            <instrumentation android:name="{ENTRY}" android:targetPackage="{TARGET}"/>
        </manifest>""", encoding="utf8")
        aapt, align = sdk / ("aapt2" + suffix), sdk / ("zipalign" + suffix)
        run(aapt, "link", "--manifest", "AndroidManifest.xml", "-I", android, "-o", "raw.apk")
        with zipfile.ZipFile(work / "raw.apk", "a") as apk:
            apk.write(work / "classes.dex", "classes.dex")
        run(align, "4", "raw.apk", "unsigned.apk")
        run(align, "-c", "4", "unsigned.apk")
        tree = run(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", "unsigned.apk", read=True)
        require(tree.count("E: instrumentation") == 1 and all(s in tree for s in (ENTRY, PACKAGE, TARGET))
                and not re.search(r"E: (activity|receiver|provider|service|uses-permission)", tree), "manifest")
        dump = run(sdk / ("dexdump" + suffix), "classes.dex", read=True)
        definitions = re.findall(r"Class descriptor\s*:\s*'([^']+)'", dump)
        require("Lcom/cloud/movie/History138;" in definitions and all(
            s.startswith("Lcom/cloud/movie/History138") for s in definitions), "probe definitions")
        destination.parent.mkdir(parents=True, exist_ok=True)
        with (work / "unsigned.apk").open("rb") as source, destination.open("xb") as output:
            shutil.copyfileobj(source, output)
        print(f"UNSIGNED {args.apk.resolve()} target={TARGET} sha256={hashlib.sha256(args.apk.read_bytes()).hexdigest()}")


def record(path, phase):
    data = path.read_bytes()
    text = data.decode("utf16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig")
    require("INSTRUMENTATION_FAILED" not in text and "INSTRUMENTATION_ABORTED" not in text
            and text.count("HISTORY138") == 1, "missing, failed or duplicate instrumentation")
    tail = "sampleMs=19037 seekMs=60037 expectedMs=61537" if phase == "WRITE" else "index=3 resumeMs=61537"
    match = re.fullmatch(r"INSTRUMENTATION_RESULT: stream=HISTORY138 " + phase
                         + r" receipt=([0-9a-f]{32}-[1-9]\d{0,8}-[1-9]\d{0,14}-[1-9]\d{12})"
                         + r" pid=([1-9]\d*) start=([1-9]\d*) " + tail + r"\s+INSTRUMENTATION_CODE: -1",
                         text.strip())
    require(match, "invalid " + phase + " receipt or result code (capture am instrument -w -r)")
    return match.groups()


def verify(args):
    require(args.run and re.fullmatch("[0-9a-f]{32}", args.run), "--run requires 32 lowercase hex digits")
    receipt, pid, start = record(args.write, "WRITE")
    require(receipt.split("-")[:3] == [args.run, pid, start], "wrong run or writer")
    if args.resume:
        echoed, other, newer = record(args.resume, "RESUME")
        require(receipt == echoed and pid != other and int(newer) > int(start), "mismatched process pair")
        print(f"PASS CT138 run={args.run} writer={pid} reader={other} seekMs=60037 resumeMs=61537")
    else:
        print(receipt)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--apk", type=Path, help="write a new unsigned .apk under android-mobile/build without signing or adb")
    mode.add_argument("--write", type=Path, help="validate write log and print receipt for -e receipt")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--classes", type=Path, help="compiled mobile target classes directory")
    source.add_argument("--deps", type=Path, help="local pinned mobile jar/aar cache for compiling target sources")
    parser.add_argument("--run", help="same 32 lowercase hex digits as -e run")
    parser.add_argument("--resume", type=Path, help="also check the matching resume log")
    options = parser.parse_args()
    if options.apk:
        build(options)
    else:
        verify(options)
