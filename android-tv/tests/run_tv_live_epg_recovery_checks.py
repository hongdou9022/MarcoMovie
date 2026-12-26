"""Compile real TV Java sources and invoke the EPG dialog's request lifecycle on the JVM."""
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources, ensure_android_jar, resolve_jdk_bin
from run_tv_live_autoplay_checks import EXTRA_STUBS

ROOT = Path(__file__).resolve().parents[2]


def main():
    jdk = resolve_jdk_bin()
    stubs = dict(EXTRA_STUBS)
    stubs["android/app/Dialog.java"] = """package android.app;
public class Dialog {
    public Dialog(android.content.Context context) {}
    public boolean isShowing() { return false; }
}
"""
    temp_root = ROOT / "android-tv/build/test-temp"
    temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="tv-live-epg-", dir=temp_root) as tmp:
        work = Path(tmp)
        stub_files = []
        for name, body in stubs.items():
            path = work / "stub-src" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding="utf-8")
            stub_files.append(str(path))
        stub_classes = work / "stub-classes"
        stub_classes.mkdir()
        subprocess.run([str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                        "-Xlint:-options", "-cp", str(ensure_android_jar()), "-d", str(stub_classes), *stub_files],
                       cwd=ROOT, check=True)
        cp = compile_real_android_sources(classes_dir=work / "classes", work_dir=work,
                                         test_sources=[ROOT / "android-tv/tests/TvLiveEpgRecoveryChecks.java"])
        subprocess.run([str(jdk / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
                        os.pathsep.join([str(stub_classes), *(str(p) for p in cp)]),
                        "com.cloud.movie.tv.TvLiveEpgRecoveryChecks"], cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
