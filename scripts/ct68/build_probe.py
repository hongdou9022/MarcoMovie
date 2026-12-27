"""Build one offline CT-68 playback probe. No device actions or production signing keys."""
import argparse
import os
from pathlib import Path
import secrets
import sys
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ct66.fixture import Build, ROOT, digest, require, run


def build(edition, ffmpeg, work):
    b = Build(work, edition)
    package = f'local.ct68.{edition}.p{secrets.token_hex(8)}'
    for size in ('640x360', '1280x720'):
        run(ffmpeg, '-loglevel', 'error', '-f', 'lavfi', '-i', f'testsrc=size={size}:rate=12',
            '-t', '135', '-c:v', 'libx264', '-crf', '31', '-preset', 'veryfast', '-threads', '2',
            '-g', '12', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', f'{size}.mp4', cwd=work)

    # Generate the real R class, but expose only the fixture panel to instrumentation.
    manifest = f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="{package}" android:versionCode="1">
        <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
        <uses-permission android:name="android.permission.INTERNET"/>
        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
        <application android:allowBackup="false" android:label="CT68 {edition}" android:testOnly="true"
                android:usesCleartextTraffic="true" android:theme="@android:style/Theme.Material.NoActionBar.Fullscreen">
            <activity android:name="{b.namespace}.Probe$Panel" android:exported="false"/>
        </application>
        <instrumentation android:name="{b.namespace}.Probe" android:targetPackage="{package}"/>
    </manifest>'''
    (work / 'AndroidManifest.xml').write_text(manifest, 'utf8')
    src = b.module / 'src/main'
    gen = work / 'generated'
    gen.mkdir()
    run(b.sdk / 'aapt2', 'compile', '--dir', src / 'res', '-o', 'res.zip', cwd=work)
    run(b.sdk / 'aapt2', 'link', '--manifest', src / 'AndroidManifest.xml', '-I', b.jar,
        '--java', gen, '-o', 'resources.apk', 'res.zip', cwd=work)
    run(b.sdk / 'aapt2', 'link', '--manifest', 'AndroidManifest.xml', '-I', b.jar,
        '-o', 'unsigned.apk', 'res.zip', cwd=work)

    probe = Path(__file__).with_name('Probe.java.in').read_text('utf8')
    if edition == 'mobile':
        bindings = dict(JOURNAL='MobileLineJournal', SAMPLE='observe',
                        RANK='MobileLineJournal.ranked(a, site, v, null, null, v.lines)',
                        RENEW='MobileCmsRenewal.renewed(v, line, ep, fresh, mark)')
    else:
        bindings = dict(JOURNAL='TvRouteHistory', SAMPLE='sample',
                        RANK='TvRouteHistory.prioritize(a, site, v, null, v.lines)',
                        RENEW='PlaybackController.refreshedCmsTarget(site, v, fresh, line, ep, mark).episode')
    for name, value in dict(NAMESPACE=b.namespace, **bindings).items():
        require(name in probe, 'missing playback fixture binding')
        probe = probe.replace(name, value)
    (gen / 'Probe.java').write_text(probe, 'utf8')
    sources = [*(src / 'java').rglob('*.java'), *(ROOT / 'shared/java').rglob('*.java'), gen / 'Probe.java',
               *gen.rglob('R.java')]
    (work / 'sources.txt').write_text('\n'.join(f'"{p.as_posix()}"' for p in sources), 'utf8')
    deps = list(b.dependencies())
    classes = work / 'classes'
    classes.mkdir()
    run(b.bin / 'javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options',
        '-classpath', os.pathsep.join(map(str, [b.jar, *deps])), '-d', classes, '@sources.txt', cwd=work)
    with ZipFile(work / 'app.jar', 'w') as archive:
        for p in classes.rglob('*.class'):
            archive.write(p, p.relative_to(classes).as_posix())
    (work / 'dex').mkdir()
    run(b.bin / 'java', '-Xmx1600m', '-cp', b.sdk / 'lib/d8.jar', 'com.android.tools.r8.D8',
        '--release', '--min-api', '23', '--lib', b.jar, '--output', 'dex', 'app.jar', *deps, cwd=work)
    with ZipFile(work / 'unsigned.apk', 'a', ZIP_DEFLATED) as apk:
        for p in (work / 'dex').glob('*.dex'):
            apk.write(p, p.name)
        for p in work.glob('*.mp4'):
            apk.write(p, 'assets/' + p.name)

    env = dict(os.environ, CT68_PASS=secrets.token_hex(24))
    run(b.bin / 'keytool', '-genkeypair', '-alias', 'fixture', '-keystore', 'probe.p12',
        '-storepass:env', 'CT68_PASS', '-keyalg', 'RSA', '-validity', '2',
        '-dname', 'CN=CT68', env=env, cwd=work)
    run(b.sdk / 'zipalign', '4', 'unsigned.apk', 'aligned.apk', cwd=work)
    path = work / 'probe.apk'
    run(*b.signer, 'sign', '--ks', 'probe.p12', '--ks-pass', 'env:CT68_PASS',
        '--v4-signing-enabled', 'false', '--out', path, 'aligned.apk', env=env, cwd=work)
    b.certificate(path)
    info = run(b.sdk / 'aapt2', 'dump', 'badging', path, cwd=work)
    require(info.startswith(f"package: name='{package}'"), 'unexpected package name')
    output = work.parent / (package + '.apk')
    with output.open('xb') as target:
        target.write(path.read_bytes())
    print(output, digest(output))
    print(f'{package}/{b.namespace}.Probe')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('edition', choices=['mobile', 'tv'])
    parser.add_argument('--ffmpeg', default='ffmpeg', help='FFmpeg executable with libx264')
    args = parser.parse_args()
    folder = ROOT / ('android-' + args.edition) / 'build' / 'ct68-probes'
    folder.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=folder) as root:
        build(args.edition, args.ffmpeg, Path(root))
