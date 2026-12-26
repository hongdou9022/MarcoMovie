"""Offline JVM checks for CloudSync v2 (WebDAV, LAN sync, tombstones, and MainActivity restart history checks)."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
JDK = resolve_jdk_bin()

with tempfile.TemporaryDirectory(prefix="cloud-sync-checks-") as tmp:
    work_dir = Path(tmp)
    classes_dir = work_dir / "classes"
    runtime_cp = compile_real_android_sources(
        classes_dir=classes_dir,
        work_dir=work_dir,
        test_sources=[ROOT / "android-tv/tests/CloudSyncChecks.java"],
        extra_runtime_stubs={"android/os/Looper.java": """package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    private final Thread thread = Thread.currentThread();
    public static Looper getMainLooper() { return MAIN; }
    public static Looper myLooper() { return Thread.currentThread()==MAIN.thread ? MAIN : null; }
    public Thread getThread() { return thread; }
}
"""},
    )
    subprocess.run(
        [
            str(JDK / ("java" + SUFFIX)),
            "-Dfile.encoding=UTF-8",
            "-cp",
            os.pathsep.join(str(p) for p in runtime_cp),
            "com.cloud.movie.tv.CloudSyncChecks",
        ],
        cwd=ROOT,
        check=True,
    )
