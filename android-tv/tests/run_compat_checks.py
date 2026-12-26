from pathlib import Path
import os, subprocess, sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

work = ROOT / 'android-tv/build/compat-check'
# History can now consult the actual line selection and cross-source identity code.
classpath = compile_real_android_sources(
    classes_dir=work / 'classes',
    work_dir=work,
    test_sources=[ROOT / 'android-tv/tests/CompatChecks.java'],
)
result = subprocess.run(
    [
        str(resolve_jdk_bin() / ('java' + SUFFIX)),
        '-Dfile.encoding=UTF-8',
        '-Dmarco.compat.classpath=' + os.pathsep.join(map(str, classpath)),
        '-cp',
        os.pathsep.join(map(str, classpath)),
        'com.cloud.movie.tv.CompatChecks',
        str(ROOT),
    ],
    capture_output=True,
    text=True,
    encoding='utf8',
)
print(result.stdout)
if result.returncode:
    print(result.stderr, file=sys.stderr)
    result.check_returncode()
(ROOT / 'android-tv/tests/compat-results.txt').write_text(result.stdout, encoding='utf8')
