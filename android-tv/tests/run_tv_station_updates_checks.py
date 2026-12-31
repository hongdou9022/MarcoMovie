"""TV-only, offline. Exercise the real manager with ephemeral publisher keys and synthetic bytes."""
from pathlib import Path
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import zipfile

from java_dependencies import ensure_java_dependencies, ensure_json_jar, verified_file
from android_compile_support import resolve_jdk_bin, SUFFIX

root = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(root / "scripts" / "ct58"))
from stubs import sources

tv = root / "android-tv"
pkg = "com.cloud.movie.tv"
src = tv / "src/main/java/com/cloud/movie/tv"
jdk = resolve_jdk_bin()
deps = [ensure_json_jar(), *ensure_java_dependencies("OkHttp", "Okio")]
manifest = json.loads((tv / "media-dependencies.json").read_text("utf-8"))
kotlin = next(d for d in manifest if d["name"] == "kotlin-stdlib")
library = root / "tools/java-dependencies" / kotlin["url"].rsplit("/", 1)[1]
verified_file(library, kotlin["url"], kotlin["sha256"])
deps.append(library)


def apk(path, abi, machine):
    header = bytearray(2048)
    header[:6] = b'\x7fELF' + bytes([2 if machine == 183 else 1, 1])
    header[18] = machine
    with zipfile.ZipFile(path, "w") as z:
        z.writestr(f"lib/{abi}/libfixture.so", header)


with tempfile.TemporaryDirectory(prefix="tv-ct145-") as temp:
    work = Path(temp)
    classes = work / "classes"
    classes.mkdir()
    cp = os.pathsep.join(map(str, [classes, *deps]))
    js = work / "UpgradeChecks.java"
    js.write_text((root / "scripts/ct58/UpgradeChecks.java").read_text("utf8")
                  .replace("package fixture;", f"package {pkg};"), encoding="utf8")
    base64 = work / "Base64.java"
    base64.write_text("""package android.util;
public class Base64 {
  public static final int NO_WRAP = 2;
  public static byte[] decode(String raw, int flags) {return java.util.Base64.getDecoder().decode(raw);}
  public static String encodeToString(byte[] raw, int flags) {return java.util.Base64.getEncoder().encodeToString(raw);}
}""", encoding="utf8")
    production = ["UpdateManager", "UpdateRelease", "UpdatePolicy", "TvUpdateManifest",
                  "CloudTvUpdateKey", "TvUpdateStation", "TvUpdateTransport"]
    subprocess.run([jdk / ("javac"+SUFFIX), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-Xlint:-options", "-cp", cp, "-d", classes, *sources(work, pkg),
                    base64, js, tv / "tests/TvStationUpdateChecks.java",
                    *(src / (name+".java") for name in production)], check=True)
    for sdk, abi in [(23, "armeabi-v7a"), (24, "armeabi-v7a"), (35, "arm64-v8a")]:
        case = work / str(sdk)
        case.mkdir()
        arch = {"armeabi-v7a": 40, "arm64-v8a": 183}
        other = next(a for a in arch if a != abi)
        apk(case / "candidate.apk", abi, arch[abi])
        apk(case / "opposite.apk", other, arch[other])
        apk(case / "relabeled.apk", abi, arch[other])
        body = (case / "candidate.apk").read_bytes()
        feed = dict(schema=2, versionCode=140, versionName="1.0.140", platform="android-tv",
                    minSdk=23, channel="preview", artifacts={abi: dict(
                        size=len(body), sha256=hashlib.sha256(body).hexdigest(),
                        url="https://github.com/hongdou9022/MarcoMovie/releases/download/"
                            f"cloudtv-android-tv-v1.0.140/MarcoMovie-1.0.140-android-tv-{abi}.apk")})
        (case / "old.json").write_text(json.dumps(feed), encoding="utf8")
        cmd = [jdk / ("java"+SUFFIX), "-Dfile.encoding=UTF-8", f"-Dsdk={sdk}", f"-Dabi={abi}", "-cp", cp]
        subprocess.run([*cmd, pkg+".UpgradeChecks", "old.json", "candidate.apk", "opposite.apk",
                        "fixture-signer", "different-signer"], cwd=case, check=True, timeout=30)
        subprocess.run([*cmd, pkg+".TvStationUpdateChecks"], cwd=case, check=True, timeout=40)
