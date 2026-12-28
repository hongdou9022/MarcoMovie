"""Build the app-owned API 23 compatibility library without importing either APK builder."""
import os
from pathlib import Path
import subprocess

from native_elf import inspect_elf

NATIVE = Path(__file__).resolve().parent / 'native'
SONAME = 'libmarco_python_compat23.so'
TARGETS = {
    'armeabi-v7a': ('armv7a-linux-androideabi23', 32, 40),
    'arm64-v8a': ('aarch64-linux-android23', 64, 183),
}


def build_compat(ndk, build_dir, abi) -> bytes:
    """Return the library bytes for one ABI under the caller's module build/python directory."""
    if abi not in TARGETS:
        raise ValueError(f'Unsupported Python compatibility ABI: {abi}')
    triple, bits, machine = TARGETS[abi]
    ndk = Path(ndk)
    clang = ndk / 'bin' / ('clang.exe' if os.name == 'nt' else 'clang')
    output = Path(build_dir) / 'so' / abi / SONAME
    output.parent.mkdir(parents=True, exist_ok=True)
    exports = NATIVE / f'python_api23_compat{bits}.map'
    # Android M searches DF_1_GLOBAL objects. Keep these exports unversioned.
    subprocess.run([
        clang, '--target=' + triple, '--sysroot=' + str(ndk / 'sysroot'),
        '-std=c11', '-shared', '-fPIC', '-O2', '-Wall', '-Wextra', '-Werror',
        '-Wl,--no-undefined,--no-undefined-version,--as-needed',
        '-Wl,-soname,' + SONAME, '-Wl,-z,global', '-Wl,-z,max-page-size=16384',
        '-Xlinker', '--version-script=' + str(exports),
        NATIVE / 'python_api23_compat.c', '-o', output,
    ], check=True)
    data = output.read_bytes()
    elf = inspect_elf(data)
    if elf['bits'] != bits or elf['machine'] != machine or not elf['compatible_16kb']:
        raise RuntimeError(f'Invalid Python compatibility ELF for {abi}: {elf}')
    return data
