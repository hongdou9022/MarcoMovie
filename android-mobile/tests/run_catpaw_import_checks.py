"""Compile real mobile import code; the child JVM intercepts all HTTP(S) without running Node."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
STUBS = {
    "android/content/Context.java": """package android.content;
public class Context {
    public Context getApplicationContext() { return this; }
    public java.io.File getFilesDir() { return new java.io.File(System.getProperty("fixture.files")); }
}""",
    "android/util/Base64.java": """package android.util;
public class Base64 {
    public static final int NO_WRAP = 2;
    public static String encodeToString(byte[] bytes, int flags) {
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }
}""",
}

with tempfile.TemporaryDirectory(prefix="mobile-catpaw-import-") as tmp:
    work = Path(tmp)
    cp = compile_real_android_sources(
        classes_dir=work / "classes",
        work_dir=work,
        test_sources=[ROOT / "android-mobile/tests/MobileCatPawImportChecks.java"],
        extra_runtime_stubs=STUBS,
    )
    subprocess.run(
        [
            resolve_jdk_bin() / ("java" + SUFFIX),
            "-Dfile.encoding=UTF-8",
            "-Dfixture.files=" + str(work / "files"),
            "-cp",
            os.pathsep.join(map(str, cp)),
            "com.cloud.movie.MobileCatPawImportChecks",
        ],
        check=True,
        cwd=ROOT,
    )
