"""Offline APK checks. Do not initialize the build's signing environment here."""
import os
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

RELEASE_SIGNER_SHA256 = '2549f01e89c41201ea171847048228c6df79a7c57fff2ec9a439195c757a80de'
ELF_ABIS = {'arm64-v8a': (64, 183), 'armeabi-v7a': (32, 40)}


def verify_apk(path, abi, expected):
    """Validate the shipped APK itself, independently of build-validation JSON."""
    from native_elf import inspect_apk
    from sync_movie_mirror import apk_identity

    if apk_identity(path.read_bytes()) != expected:
        raise ValueError(f'APK manifest mismatch: {path.name}')
    with ZipFile(path) as apk:
        if apk.testzip() is not None:
            raise ValueError(f'Corrupt APK: {path.name}')
    libs = inspect_apk(path)
    if not libs or any(lib['path'].split('/')[:-1] != ['lib', abi] or
                       (lib['bits'], lib['machine']) != ELF_ABIS[abi] for lib in libs):
        raise ValueError(f'Unexpected native architecture: {path.name}')

    if not os.environ.get('MARCOMOVIE_BUILD_TOOLS'):
        raise ValueError('Set MARCOMOVIE_BUILD_TOOLS to the Android SDK build-tools directory')
    sdk = Path(os.environ['MARCOMOVIE_BUILD_TOOLS'])
    jdk = os.environ.get('MARCOMOVIE_JDK') or os.environ.get('JAVA_HOME')
    java = Path(jdk) / 'bin/java' if jdk else 'java'
    subprocess.run([sdk / 'zipalign', '-c', '4', path], check=True)
    check = subprocess.run(
        [java, '-jar', sdk / 'lib/apksigner.jar', 'verify', '--print-certs', path],
        capture_output=True, encoding='utf8', errors='replace')
    if check.returncode:
        raise ValueError(f'APK signature verification failed: {path.name}')
    certs = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$', check.stdout, re.M)
    if len(certs) != 1:
        raise ValueError(f'Expected one verified APK signer: {path.name}')
    return certs[0].lower()
