"""CT-112. Exercise the TV initializer with local assets and a JVM stand-in for JNI."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin

BASE = "7051be7e982093d452c9b35aa1d136b6320db616"
TV = ROOT / "android-tv"
ENGINE = TV / "src/main/java/com/cloud/movie/tv/NativePythonEngine.java"
PACKAGES = ("requests", "urllib3", "certifi", "idna", "charset_normalizer", "soupsieve", "pyaes")
EXTENSIONS = ("_ssl", "_socket", "_hashlib", "_ctypes", "_struct", "_json", "binascii", "math", "select", "zlib")
PROBES = (
    "stdlib-pyc.zip", "runner/android_runner.py", "runner/base/spider.py", "site-packages/certifi/cacert.pem",
    *(f"site-packages/{name}/__init__.py" for name in PACKAGES),
    *(f"lib-dynload/{name}.cpython-311.so" for name in EXTENSIONS),
)
STUBS = {
    "android/content/Context.java": "package android.content; public class Context {}",
    "android/app/Application.java": """package android.app;
import android.content.res.AssetManager;
public class Application extends android.content.Context {
    public java.io.File getFilesDir() { return new java.io.File("files"); }
    public AssetManager getAssets() { return new AssetManager(); }
}""",
    "android/content/res/AssetManager.java": """package android.content.res;
import java.io.*;
public class AssetManager {
    public InputStream open(String name) throws IOException {
        if (Boolean.getBoolean("fixture.hit") && !name.equals("python-native/runtime-version.txt")) {
            // ABI selection may open and close the ZIPs to check availability.
            return new InputStream() {
                public int read() { throw new AssertionError("cache hit read " + name); }
            };
        }
        return new FileInputStream(name);
    }
}""",
    "android/os/Build.java": """package android.os;
public class Build {
    public static final String[] SUPPORTED_ABIS = {"arm64-v8a", "armeabi-v7a"};
}""",
    "android/os/Process.java": """package android.os;
public class Process {
    public static boolean is64Bit() { return Boolean.getBoolean("fixture.64"); }
}""",
}


def stage_assets(work, runtime):
    assets = work / "python-native"
    assets.mkdir()
    (assets / "base").mkdir()
    for name in ("android_runner.py", "base/spider.py"):
        shutil.copyfile(TV / "src/main/assets/python-native" / name, assets / name)
    if runtime:
        for name in ("lib-dynload-armeabi-v7a.zip", "lib-dynload-arm64-v8a.zip", "site-packages.zip"):
            shutil.copyfile(runtime / name, assets / name)
        shutil.copyfile(runtime / "assets/python-native/stdlib-pyc.zip", assets / "stdlib-pyc.zip")
        return
    with ZipFile(assets / "stdlib-pyc.zip", "w", ZIP_DEFLATED) as z:
        z.writestr("os.pyc", b"stdlib")
    with ZipFile(assets / "site-packages.zip", "w", ZIP_DEFLATED) as z:
        z.writestr("certifi/cacert.pem", b"fixture")
        for package in PACKAGES:
            z.writestr(package + "/__init__.py", package)
    for abi in ("armeabi-v7a", "arm64-v8a"):
        with ZipFile(assets / f"lib-dynload-{abi}.zip", "w", ZIP_DEFLATED) as z:
            for module in EXTENSIONS:
                z.writestr(module + ".cpython-311.so", abi + "-" + module)


def run(work, cp, mode, source, runtime):
    work.mkdir()
    stage_assets(work, runtime)
    # Replace only the native declaration. Keep the complete Java initializer, ABI
    # selection, copies, extraction, marker handling and error parsing unchanged.
    start = source.index("private static native byte[] nativeInit(")
    end = source.index(";", start)
    engine = work / ENGINE.name
    engine.write_text(source[:start] + """private static byte[] nativeInit(byte[]... paths) {
        return TvPythonCacheChecks.init(paths);
    }""" + source[end + 1:], encoding="utf-8")
    jdk = resolve_jdk_bin()
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-Xlint:-options", "-d", work, "-cp", os.pathsep.join(map(str, [cp[0], *cp[2:]])),
                    engine, Path(__file__).with_name("TvPythonCacheChecks.java").resolve()],
                   cwd=work, check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", os.pathsep.join(map(str, [work, *cp])),
                    "com.cloud.movie.tv.TvPythonCacheChecks", mode, *PROBES], cwd=work, check=True, timeout=120)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true", help="also reproduce the CT-112 baseline")
    parser.add_argument("--runtime-dir", type=Path, help="read both ABI archives from a TV build/python")
    args = parser.parse_args()
    build = TV / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct112-") as tmp:
        work = Path(tmp)
        cp = compile_real_android_sources(work / "classes", work, [], extra_runtime_stubs=STUBS)
        if args.compare_base:
            original = subprocess.check_output(
                ["git", "show", BASE + ":" + ENGINE.relative_to(ROOT).as_posix()], cwd=ROOT)
            run(work / "base", cp, "base", original.decode("utf-8"), args.runtime_dir)
        run(work / "current", cp, "current", ENGINE.read_text(encoding="utf-8"), args.runtime_dir)


if __name__ == "__main__":
    main()
