"""Pure JVM checks for TV input, config transfer, and subscription flows."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
JDK = resolve_jdk_bin()

with tempfile.TemporaryDirectory(prefix='tv-input-checks-') as tmp:
    work_dir = Path(tmp)
    classes_dir = work_dir / 'classes'
    runtime_cp = compile_real_android_sources(
        classes_dir=classes_dir,
        work_dir=work_dir,
        test_sources=[ROOT / 'android-tv/tests/TvInputChecks.java'],
    )
    run_cp = os.pathsep.join(str(p) for p in runtime_cp)
    subprocess.run([
        str(JDK / ('java' + SUFFIX)),
        '-Dfile.encoding=UTF-8',
        '-Dsun.net.http.allowRestrictedHeaders=true',
        '-cp', run_cp,
        'com.pilipala.marcomovie.TvInputChecks',
    ], cwd=ROOT, check=True)
