"""CT-145. Compile the Android sources, then exercise the updater with test-only signing and transport."""
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
import zipfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin

TESTS = Path(__file__).resolve().parent
SRC = TESTS.parent / "src/main/java/com/cloud/movie"
PACKAGE = "com/cloud/movie/"
PUBLISH = r"""
import { signingFixture, payload, release, repository } from './web/tests/update-fixture.mjs';
const publisher = signingFixture(), doc = payload(7);
const mobile = (build, channel='stable') => {
    const r = release('android-mobile', build, channel);
    const assets = JSON.parse(process.argv[1]);
    for (const abi of Object.keys(r.artifacts)) Object.assign(r.artifacts[abi], assets[abi]);
    return r;
};
doc.releases[0] = mobile(222);
doc.releases.push(mobile(223,'preview'));
const out = {spki:publisher.spki};
const answer = (data, channel='stable') => ({
    repository:repository.toLowerCase(), channel, state:'available',
    proxies:['https://cdn.example.org/one/', 'https://cdn.example.org/two/', 'https://cdn.example.org/three/',
             'https://cdn.example.org/four/', 'https://cdn.example.org/five/', 'https://cdn.example.org/six/'],
    manifest:publisher.envelope(data)
});
out.good = answer(doc);
out.preview = answer(doc, 'preview');
out.wrongKey = {...out.good, manifest:signingFixture().envelope(doc)};
for (const [name, fn] of Object.entries({
    url: (d,r,a) => a.url += '?download=1',
    wrongCase: (d,r,a) => a.url = a.url.toLowerCase(),
    store: d => d.releases[3].artifacts.arm64.url = 'https://apps.apple.com/us/app/name/id123',
    beta: d => d.releases[3].artifacts.arm64.url = 'https://testflight.apple.com/join/ABC',
    fakeBeta: d => d.releases[3].artifacts.arm64.url = 'https://testflight.apple.com/join/ABC?redirect=1',
    size: (d,r,a) => a.size = 134217729,
    hash: (d,r,a) => a.sha256 = 'A'.repeat(64),
    build: (d,r) => r.build = '222',
    version: (d,r) => r.versionName += '-beta',
    duplicate: (d,r) => d.releases.push(r),
    future: d => d.issuedAt += 900000,
    expired: d => d.expiresAt = d.issuedAt + 1,
    tooLong: d => d.expiresAt = d.issuedAt + 367 * 86400000,
    schema: d => d.schema++,
    system: (d,r) => r.minOS = 100,
    noMobile: d => d.releases = d.releases.filter(r => r.platform !== 'android-mobile'),
    replaced: (d,r) => r.notes += ' new',
    rollback: d => d.serial--,
    arm32: (d,r) => delete r.artifacts['arm64-v8a'],
    arm64: (d,r) => delete r.artifacts['armeabi-v7a'],
    tie: d => d.releases[d.releases.length-1] = mobile(222,'preview'),
    ambiguous: d => d.releases[d.releases.length-1].build = 222,
})) {
    const x = structuredClone(doc), r = x.releases[0];
    fn(x,r,Object.values(r.artifacts)[0]);
    out[name] = answer(x);
}
console.log(JSON.stringify(out));
"""


def package_assets(work):
    assets = {}
    for abi, kind, machine in (("arm64-v8a", 2, 183), ("armeabi-v7a", 1, 40)):
        target = work / (abi + ".apk")
        header = bytearray(20)
        header[0:6] = b"\x7fELF" + bytes([kind, 1])
        header[18] = machine
        with zipfile.ZipFile(target, "w") as archive:
            archive.writestr("lib/" + abi + "/libtest.so", header)
        data = target.read_bytes()
        assets[abi] = {"size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
    return assets


def runtime(spki):
    # Reuse the isolated PackageManager from ct58. Compile UpdateManager again
    # against those JVM class descriptors. No Android or repository key edits.
    stubs = runpy.run_path(str(ROOT / "scripts/ct58/stubs.py"))["STUBS"]
    result = {n + ".java": "package " + n.rsplit("/", 1)[0].replace("/", ".") + ";\n" + v
              for n, v in stubs.items()}
    prefs = "android/content/SharedPreferences.java"
    if "getBoolean(" not in result[prefs]:
        result[prefs] = result[prefs].replace("public class Editor {", """
    public boolean getBoolean(String k, boolean d){return Boolean.parseBoolean(getString(k, "" + d));}
    public class Editor {
        public Editor putBoolean(String k, boolean v){return putString(k, "" + v);}
    """)
    result["android/util/Base64.java"] = """package android.util;
public class Base64 {
    public static final int NO_WRAP = 2;
    public static byte[] decode(String value,int flags){return java.util.Base64.getDecoder().decode(value);}
    public static String encodeToString(byte[] value,int flags){return java.util.Base64.getEncoder().encodeToString(value);}
}"""
    for unit in ("CloudTvUpdates", "CloudTvUpdateManifest", "UpdateManager"):
        result[PACKAGE + unit + ".java"] = (SRC / (unit + ".java")).read_text("utf8")
    result[PACKAGE + "CloudTvUpdateKey.java"] = (
        'package com.cloud.movie; class CloudTvUpdateKey {static final String SPKI="' + spki + '";}')
    result[PACKAGE + "MobileSiteUpdateChecks.java"] = (TESTS / "MobileSiteUpdateChecks.java.in").read_text("utf8")
    return result


def main():
    (TESTS.parent / "build").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct145-", dir=TESTS.parent / "build") as tmp:
        work = Path(tmp)
        fixtures = json.loads(subprocess.check_output(
            ["node", "--input-type=module", "-e", PUBLISH, json.dumps(package_assets(work))],
            cwd=ROOT, encoding="utf8", timeout=45))
        shims = runtime(fixtures.pop("spki"))
        (work / "answers.json").write_text(json.dumps(fixtures), "utf8")
        classes, stubs, *libs = compile_real_android_sources(work / "classes", work, [], shims)
        for abi, sdk in (("armeabi-v7a", 23), ("arm64-v8a", 35)):
            wd = work / abi
            wd.mkdir()
            subprocess.run([resolve_jdk_bin() / ("java" + SUFFIX), "-Dfile.encoding=UTF-8",
                            "-Dabi=" + abi, "-Dsdk=" + str(sdk), "-cp",
                            os.pathsep.join(map(str, [stubs, classes, *libs])),
                            "com.cloud.movie.MobileSiteUpdateChecks"], cwd=wd, timeout=30, check=True)


if __name__ == "__main__":
    main()
