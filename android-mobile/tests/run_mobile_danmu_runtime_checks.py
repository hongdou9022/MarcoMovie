# SPDX-License-Identifier: GPL-3.0-only
"""Compile the actual Android host, test its JVM helpers and run the fixed JS with an offline mock."""
import json
import os
import subprocess
import zipfile
from pathlib import Path
from tempfile import TemporaryDirectory

from android_compile_support import ROOT, SUFFIX, ensure_android_jar, resolve_jdk_bin
from java_dependencies import JAVA_DEPENDENCIES_DIR, ensure_java_dependencies, ensure_json_jar, verified_file

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/cloud/movie"
jdk = resolve_jdk_bin()
android = ensure_android_jar()
http, io, js, aar = ensure_java_dependencies("OkHttp", "Okio", "wrapper-java", "wrapper-android")
media = json.loads((tests.parent / "media-dependencies.json").read_text(encoding="utf-8"))
item = next(entry for entry in media if entry["name"] == "kotlin-stdlib")
kotlin = JAVA_DEPENDENCIES_DIR / item["url"].rsplit("/", 1)[1]
verified_file(kotlin, item["url"], item["sha256"])
org_json = ensure_json_jar()
build = tests.parent / "build"
build.mkdir(exist_ok=True)
with TemporaryDirectory(dir=build) as folder:
    output = Path(folder)
    with zipfile.ZipFile(aar) as archive:
        classes = Path(archive.extract("classes.jar", output))
    compile_cp = os.pathsep.join(map(str, [android, http, io, kotlin, js, classes]))
    sources = [src / (name + ".java") for name in [
        "QuickJsDeadline", "DanmuProvider", "MobileDanmuRuntime", "MobileDanmuHttp",
        "MobileDanmuScript", "MobileDanmuTencent",
    ]]
    # Android declares JSONException checked, while the JVM org.json JAR does not.
    # Exercise both compilation modes used by the app and its standalone test harnesses.
    aosp = output / "aosp"
    aosp.mkdir()
    javac = [jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-source", "8", "-target", "8",
             "-Xlint:-options"]
    # android.jar declares native logging methods. Capture DEBUG output in memory on the JVM.
    log = output / "Log.java"
    log.write_text("""
package android.util;
public class Log {
    public static final int DEBUG = 3;
    public static boolean enabled;
    public static final java.util.List<String> lines = new java.util.ArrayList<>();
    public static boolean isLoggable(String tag, int level) {
        return enabled && level == DEBUG && "CloudDanmu".equals(tag);
    }
    public static int d(String tag, String line) { lines.add(line); return 0; }
}
""", encoding="utf-8")
    subprocess.run([*javac, "-d", aosp, *(tests / "lib/aosp-json").rglob("*.java")], check=True)
    for engine in (aosp, org_json):
        cp = compile_cp if engine == aosp else os.pathsep.join([str(org_json), compile_cp])
        runtime_cp = os.pathsep.join(map(str, [output, engine, compile_cp]))
        subprocess.run([*javac, "-d", output, "-cp", cp, log, *sources,
                        tests / "MobileDanmuRuntimeChecks.java"], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", runtime_cp,
                        "com.cloud.movie.MobileDanmuRuntimeChecks"], check=True, timeout=15)
subprocess.run(["node", tests / "mobile_danmu_engine.cjs"], check=True, timeout=15)
