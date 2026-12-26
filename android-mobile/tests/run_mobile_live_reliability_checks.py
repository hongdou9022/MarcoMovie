"""CT-42 host checks against the real mobile/tablet Android sources; no device or media playback."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
CHECKS = ("MobileLiveRefreshChecks", "MobileLiveEpgSessionChecks")


def main():
    temp_root = ROOT / "android-mobile/build/test-temp"
    temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct42-live-", dir=temp_root) as tmp:
        work_dir = Path(tmp)
        runtime_cp = compile_real_android_sources(
            classes_dir=work_dir / "classes",
            work_dir=work_dir,
            test_sources=[ROOT / f"android-mobile/tests/{name}.java" for name in CHECKS],
        )
        for name in CHECKS:
            subprocess.run(
                [str(resolve_jdk_bin() / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
                 os.pathsep.join(str(path) for path in runtime_cp), "com.cloud.movie." + name, str(ROOT)],
                cwd=ROOT,
                check=True,
            )


if __name__ == "__main__":
    main()
