"""CT-113. Exercise mobile Python cache initialization on the JVM, up to the JNI boundary."""

import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_api23_callback_checks import check_jar

TESTS = Path(__file__).resolve().parent
SOURCE = "android-mobile/src/main/java/com/cloud/movie/NativePythonEngine.java"
BASE = "7051be7e982093d452c9b35aa1d136b6320db616"
ABIS = ("armeabi-v7a", "arm64-v8a")
STUBS = {
    "android/content/Context.java": "package android.content; public abstract class Context {}",
    "android/app/Application.java": """package android.app;
public class Application extends android.content.Context {
    public java.io.File getFilesDir() { return new java.io.File("files"); }
    public android.content.res.AssetManager getAssets() { return new android.content.res.AssetManager(); }
}""",
    "android/content/res/AssetManager.java": """package android.content.res;
public class AssetManager {
    public java.io.InputStream open(String path) throws java.io.IOException {
        return com.cloud.movie.MobilePythonCacheChecks.openAsset(path);
    }
}""",
    "android/os/Build.java": """package android.os;
public class Build { public static String[] SUPPORTED_ABIS = {"arm64-v8a", "armeabi-v7a"}; }""",
    "android/os/Process.java": """package android.os;
public class Process { public static boolean is64Bit() { return Boolean.getBoolean("test.process64"); } }""",
}


def assets(folder, apk):
    target = folder / "python-native"
    (target / "base").mkdir(parents=True)
    if apk:
        # Copy only the runtime assets. Never load the native libraries on the host.
        with zipfile.ZipFile(apk) as archive:
            prefix = "assets/python-native/"
            abi, = (a for a in ABIS if prefix + f"lib-dynload-{a}.zip" in archive.namelist())
            for name in ("runtime-version.txt", "stdlib-pyc.zip", "site-packages.zip",
                         "android_runner.py", "base/spider.py", f"lib-dynload-{abi}.zip"):
                (target / name).write_bytes(archive.read(prefix + name))
        return abi

    (target / "runtime-version.txt").write_text("same-version\n", encoding="utf8")
    (target / "stdlib-pyc.zip").write_bytes(b"stdlib")
    for name in ("android_runner.py", "base/spider.py"):
        (target / name).write_bytes((TESTS.parent / "src/main/assets/python-native" / name).read_bytes())
    with zipfile.ZipFile(target / "site-packages.zip", "w") as site:
        site.writestr("certifi/cacert.pem", "certificate")
        for name in ("requests", "urllib3", "certifi", "idna", "charset_normalizer", "soupsieve", "pyaes"):
            site.writestr(name + "/__init__.py", name)
        site.writestr("certifi/py.typed", "")
    for abi in ABIS:
        with zipfile.ZipFile(target / f"lib-dynload-{abi}.zip", "w") as modules:
            for name in ("_ssl", "_hashlib", "_json", "_sqlite3", "_ctypes", "zlib",
                         "_socket", "select", "math", "_random", "_struct", "binascii", "_csv"):
                modules.writestr(name + ".cpython-311.so", abi)
    return ABIS[0]


def run(work, cp, label, apk=None):
    folder = work / label
    abi = assets(folder, apk)
    if label == "baseline":
        source = subprocess.check_output(["git", "show", BASE + ":" + SOURCE], cwd=ROOT, encoding="utf8")
    else:
        source = (ROOT / SOURCE).read_text("utf8")
    # Supply only the native return value in the temporary copy. All Java cache logic is unchanged.
    start = source.index("private static native byte[] nativeInit(")
    end = source.index(";", start)
    java = folder / "NativePythonEngine.java"
    java.write_text(source[:start] + source[start:end].replace(" native ", " ")
                    + " { return MobilePythonCacheChecks.nativeResult(); }" + source[end + 1:], "utf8")
    jdk = resolve_jdk_bin()
    classes, _, *deps = cp
    classpath = os.pathsep.join(map(str, [folder, *cp]))
    subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                    "-cp", os.pathsep.join(map(str, [classes, *deps])), "-d", folder, java], check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-Dfile.encoding=UTF-8", "-cp", classpath,
                    "com.cloud.movie.MobilePythonCacheChecks", label, abi],
                   check=True, cwd=folder, timeout=90)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true")
    parser.add_argument("--apk", type=Path, action="append", default=[], help="Also replay a mobile ABI split")
    args = parser.parse_args()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct113-", dir=build) as tmp:
        work = Path(tmp)
        cp = compile_real_android_sources(work / "classes", work, [TESTS / "MobilePythonCacheChecks.java"], STUBS)
        with zipfile.ZipFile(work / "classes.jar", "w") as jar:
            for path in cp[0].rglob("*.class"):
                jar.write(path, path.relative_to(cp[0]).as_posix())
        check_jar(work / "classes.jar")
        if args.compare_base:
            run(work, cp, "baseline")
        run(work, cp, "current")
        for index, apk in enumerate(args.apk):
            run(work, cp, f"apk-{index}", apk)
