"""Compile TV Java with the real SDK, dependency jars and generated Android R classes.

Produces only isolated build intermediates. Does not run native builds, dex,
signing, packaging or installation, and never changes source files.
"""
from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
TV = ROOT / 'android-tv'
SDK = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or 'missing-sdk')
ANDROID = Path(os.environ.get('MARCOMOVIE_TV_ANDROID_JAR') or
               os.environ.get('MARCOMOVIE_ANDROID_JAR') or SDK / 'platforms/android-36/android.jar')
JDK = Path(os.environ.get('MARCOMOVIE_JDK') or os.environ.get('JAVA_HOME') or 'missing-jdk')
SUFFIX = '.exe' if os.name == 'nt' else ''
AAPT = Path(os.environ.get('MARCOMOVIE_BUILD_TOOLS') or SDK / 'build-tools/36.0.0') / ('aapt2' + SUFFIX)
JAVAC = JDK / 'bin' / ('javac' + SUFFIX)

def main():
    for path in (ANDROID, AAPT, JAVAC):
        if not path.is_file():
            raise RuntimeError(f'Missing tool: {path}')
    with zipfile.ZipFile(ANDROID) as jar:
        if b'BAKLAVA' not in jar.read('android/os/Build$VERSION_CODES.class'):
            raise RuntimeError('TV compile SDK must be API 36 or newer')
    output_base = ROOT / 'build/tv-library-javac'
    output_base.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix='run-', dir=output_base))
    print('Output:', work, flush=True)
    classes, generated = work / 'classes', work / 'generated'
    classes.mkdir()
    generated.mkdir()
    log = work / 'compile.log'
    def run(*args):
        command = [str(a) for a in args]
        print('Running', Path(command[0]).name, flush=True)
        with log.open('ab') as out:
            proc = subprocess.run(command, cwd=ROOT, stdout=out, stderr=subprocess.STDOUT)
        if proc.returncode:
            print(log.read_text('utf-8', errors='replace')[-16000:], flush=True)
            raise RuntimeError(f'{command[0]} failed ({proc.returncode}); see {log}')

    items = []
    for name in ('dependencies.json', 'media-dependencies.json', 'torrent-dependencies.json', 'decoder-dependencies.json'):
        manifest = TV / name
        if manifest.exists():
            items.extend(json.loads(manifest.read_text('utf-8')))
    deps, packages, overlays = [], set(), []
    for i, item in enumerate(items):
        native = item.get('native_members') or []
        if not item.get('java_classes', True) and native and not any(
            m.startswith('lib/armeabi-v7a/') for m in native):
            continue
        jar = ROOT / 'tools/java-dependencies' / item['url'].rsplit('/', 1)[1]
        if not jar.is_file():
            raise RuntimeError(f'Missing pinned dependency {jar}; install using the normal project process')
        if hashlib.sha256(jar.read_bytes()).hexdigest() != item['sha256']:
            raise RuntimeError(f'Dependency digest mismatch: {jar}')
        if jar.suffix == '.aar':
            unpack = work / 'aar' / str(i)
            unpack.mkdir(parents=True)
            with zipfile.ZipFile(jar) as archive:
                classes_jar = unpack / 'classes.jar'
                classes_jar.write_bytes(archive.read('classes.jar'))
                deps.append(classes_jar)
                pkg = ET.fromstring(archive.read('AndroidManifest.xml')).get('package')
                if pkg:
                    packages.add(pkg)
                for name in archive.namelist():
                    if name.startswith('res/') and not name.endswith('/'):
                        target = (unpack / name).resolve()
                        if not target.is_relative_to(unpack.resolve()):
                            raise RuntimeError('Unsafe AAR path')
                        target.parent.mkdir(parents=True, exist_ok=True)
                        target.write_bytes(archive.read(name))
            if (unpack / 'res').exists():
                resource = work / f'dep-res-{i}.zip'
                run(AAPT, 'compile', '--dir', unpack / 'res', '-o', resource)
                overlays.extend(['-R', resource])
        elif item.get('java_classes', True):
            deps.append(jar)
    resource = work / 'resources.zip'
    run(AAPT, 'compile', '--dir', TV / 'src/main/res', '-o', resource)
    extra = ['--extra-packages', ':'.join(sorted(packages))] if packages else []
    # The output is a resource-only archive used solely for R.java generation.
    run(AAPT, 'link', '-o', work / 'resources.ap_', '--manifest', TV / 'src/main/AndroidManifest.xml',
        '-I', ANDROID, '--java', generated, '--auto-add-overlay', *extra, *overlays, '-R', resource)
    sources = (sorted((TV / 'src/main/java').rglob('*.java')) +
               sorted((ROOT / 'shared/java').rglob('*.java')) + sorted(generated.rglob('*.java')))
    argfile = work / 'sources.txt'
    argfile.write_text('\n'.join('"' + p.as_posix() + '"' for p in sources) + '\n', 'utf-8')
    run(JAVAC, '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options',
        '-classpath', os.pathsep.join(map(str, [ANDROID, *deps])), '-d', classes, '@' + str(argfile))
    count = sum(1 for _ in classes.rglob('*.class'))
    report = {'sdk': str(ANDROID), 'sources': len(sources), 'dependencies': len(deps),
              'classes': count, 'java_compile': 'passed', 'apk': False}
    (work / 'result.json').write_text(json.dumps(report, indent=2), 'utf-8')
    print(json.dumps(report, indent=2), flush=True)

if __name__ == '__main__':
    main()
