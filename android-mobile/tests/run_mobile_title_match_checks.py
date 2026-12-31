"""CT-108. Compare the real mobile title and rating methods with the pre-change revision."""
import argparse
import filecmp
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_api23_callback_checks import check_jar

TESTS = Path(__file__).resolve().parent
BASE = "f584722cbd8c3c98b2517db572566e547a003956"
SOURCES = ("Cms", "WatchHistory", "ImmersivePoster", "SearchVariants", "TvCuratedHome",
           "MobileClearLogoAudit", "MobileDetailScreen", "MobileRatingBadges",
           # The old detail screen used the pre-CT-144 rating lookup signature.
           "TrackingRatingService", "TmdbService")

# The SDK jar throws from these Android methods. Keep all matching and cache keys in production.
STUBS = {
    "android/util/LruCache.java": """package android.util;
public class LruCache<K,V> {
    private final java.util.LinkedHashMap<K,V> data = new java.util.LinkedHashMap<>(16,.75f,true);
    private final int capacity;
    private int reads;
    public LruCache(int capacity) { this.capacity = capacity; }
    public synchronized V get(K key) { reads++; return data.get(key); }
    public synchronized V put(K key, V value) {
        V old = data.put(key, value);
        if (data.size() > capacity) data.remove(data.keySet().iterator().next());
        return old;
    }
    public synchronized int reads() { return reads; }
}""",
    "android/view/View.java": "package android.view; public class View {}",
    "android/widget/TextView.java": """package android.widget;
public class TextView extends android.view.View {
    private CharSequence text;
    private int visibility;
    public TextView(android.content.Context c) {}
    public void setText(CharSequence s) { text = s; }
    public CharSequence getText() { return text; }
    public void setVisibility(int v) { visibility = v; }
    public int getVisibility() { return visibility; }
}""",
    "android/content/Context.java": "package android.content; public class Context {}",
    "android/app/Activity.java": "package android.app; public class Activity extends android.content.Context {}",
    "com/cloud/movie/MainActivity.java": """package com.cloud.movie;
public final class MainActivity extends android.app.Activity {
    interface Done<T> { void accept(T value) throws Exception; }
}""",
}


def run(work, cp, compare):
    jdk = resolve_jdk_bin()
    classes, stubs, *deps = cp
    javac = [jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-source", "8", "-target", "8",
             "-Xlint:-options", "-cp", os.pathsep.join(map(str, [classes, *deps]))]
    # Compile against the SDK first, then put just the host shims ahead of the application.
    subprocess.run([*javac, "-d", work, TESTS / "MobileTitleMatchChecks.java"], check=True)
    paths = {"current": [work, stubs, classes, *deps]}
    if compare:
        old = work / "baseline"
        old.mkdir()
        for name in SOURCES:
            path = f"android-mobile/src/main/java/com/cloud/movie/{name}.java"
            (old / (name + ".java")).write_bytes(subprocess.check_output(
                ["git", "show", BASE + ":" + path], cwd=ROOT))
        subprocess.run([*javac, "-d", old, *sorted(old.glob("*.java"))], check=True)
        paths["baseline"] = [work, stubs, old, classes, *deps]

    for label in reversed(paths):
        subprocess.run([jdk / ("java" + SUFFIX), "-Xms128m", "-Xmx256m", "-XX:TieredStopAtLevel=1",
                        "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, paths[label])),
                        "com.cloud.movie.MobileTitleMatchChecks", label, work / (label + ".bin")],
                       check=True, cwd=ROOT, timeout=150)
    if compare:
        if not filecmp.cmp(work / "baseline.bin", work / "current.bin", shallow=False):
            raise AssertionError("Title, rank, rating or badge output differs from " + BASE)
        print("PASS byte-for-byte output comparison against", BASE)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true", help="Also compile and run the baseline from Git")
    args = parser.parse_args()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct108-", dir=build) as tmp:
        folder = Path(tmp)
        classes = folder / "classes"
        cp = compile_real_android_sources(classes, folder, [], STUBS)
        with zipfile.ZipFile(folder / "classes.jar", "w") as jar:
            for path in classes.rglob("*.class"):
                jar.write(path, path.relative_to(classes).as_posix())
        check_jar(folder / "classes.jar")
        run(folder, cp, args.compare_base)
