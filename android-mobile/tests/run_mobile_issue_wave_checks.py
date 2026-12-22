"""Pure-JVM regression checks for aspect ratio, subscription danmaku, search speed, #214/#240/#250/#251/#266/#270/#274/#291/#293."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
JDK = resolve_jdk_bin()


def main():
    with tempfile.TemporaryDirectory(prefix='mobile-issue-wave-checks-') as tmp:
        work_dir = Path(tmp)
        classes_dir = work_dir / 'classes'
        runtime_cp = compile_real_android_sources(
            classes_dir=classes_dir,
            work_dir=work_dir,
            test_sources=[ROOT / 'android-mobile/tests/MobileIssueWaveChecks.java'],
        )
        run_cp = os.pathsep.join(str(p) for p in runtime_cp)
        subprocess.run(
            [
                str(JDK / ('java' + SUFFIX)),
                '-Dfile.encoding=UTF-8',
                '-cp',
                run_cp,
                'com.cloud.movie.MobileIssueWaveChecks',
                str(ROOT),
            ],
            cwd=ROOT,
            check=True,
        )


if __name__ == '__main__':
    main()
