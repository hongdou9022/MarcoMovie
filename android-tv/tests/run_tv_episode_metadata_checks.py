"""Run structured-source, TMDB season matching and Emby metadata checks on real TV sources."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin

with tempfile.TemporaryDirectory() as tmp:
    work = Path(tmp)
    runtime = compile_real_android_sources(
        classes_dir=work / "classes",
        work_dir=work,
        test_sources=[ROOT / "android-tv/tests/TvEpisodeMetadataChecks.java"],
    )
    subprocess.run(
        [str(resolve_jdk_bin() / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
         os.pathsep.join(map(str, runtime)), "com.cloud.movie.tv.TvEpisodeMetadataChecks", *sys.argv[1:]],
        cwd=ROOT,
        check=True,
    )
    for mode in ("--seed", "--recall"):
        subprocess.run(
            [str(resolve_jdk_bin() / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
             os.pathsep.join(map(str, runtime)), "com.cloud.movie.tv.TvEpisodeMetadataChecks",
             mode, str(work)], cwd=ROOT, check=True)
    print("Public TV episode metadata survives a fresh JVM and a facts-only response.")

    # Exercise the production resolve() and public disk cache. Replace only the Android Context
    # and the TMDB request boundary; no local HTTP server or outside provider is contacted.
    context = work / "resolve-stubs/android/content/Context.java"
    context.parent.mkdir(parents=True, exist_ok=True)
    context.write_text("""package android.content;
import java.io.File;
public abstract class Context {
    public abstract File getCacheDir();
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
}
""", encoding="utf-8")
    resolve_classes = work / "resolve-classes"
    resolve_classes.mkdir()
    subprocess.run([
        str(resolve_jdk_bin() / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-source", "8",
        "-target", "8", "-Xlint:-options", "-cp", os.pathsep.join(map(str, runtime)),
        "-d", str(resolve_classes), str(context),
        str(ROOT / "android-tv/tests/TvEpisodeLanguageResolveChecks.java"),
    ], cwd=ROOT, check=True)
    subprocess.run([
        str(resolve_jdk_bin() / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
        os.pathsep.join(map(str, [resolve_classes, *runtime])),
        "com.cloud.movie.tv.TvEpisodeLanguageResolveChecks", str(work / "resolve-data"),
    ], cwd=ROOT, check=True)
