"""CT-107. Compare actual TV title, poster and badge code in isolated host JVMs."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_tv_round20_checks import RUNTIME_STUBS

BASE = "f584722cbd8c3c98b2517db572566e547a003956"
SRC = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"
CLASSES = ("Cms HotTitleCatalog TvCuratedHome TvSeriesScraper TvTitleNormalizer "
           "SearchVariants ImmersivePoster DoubanScoreRepository")
# The real bindBadge can read/write the in-memory score caches. Disable disk IO via a null
# application context. Only bind fixtures with local hits. No Android UI or device required.
STUBS = {
    "android/util/LruCache.java": RUNTIME_STUBS["android/util/LruCache.java"],
    "android/content/Context.java": """package android.content;
public class Context { public Context getApplicationContext() { return null; } }""",
    "com/cloud/movie/tv/MainActivity.java": """package com.cloud.movie.tv;
public class MainActivity extends android.content.Context {}""",
    "android/view/View.java": """package android.view;
public class View {
    private int visibility;
    private final java.util.Map<Integer,Object> tags = new java.util.HashMap<>();
    public Object getTag(int key) { return tags.get(key); }
    public void setTag(int key, Object value) { tags.put(key, value); }
    public void setVisibility(int value) { visibility = value; }
    public int getVisibility() { return visibility; }
    public void setAlpha(float value) {}
}""",
    "android/widget/TextView.java": """package android.widget;
public class TextView extends android.view.View {
    private CharSequence text = "";
    public TextView(android.content.Context context) {}
    public void setText(CharSequence value) { text = value; }
    public CharSequence getText() { return text; }
}""",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true", help="also compile the pinned git baseline")
    parser.add_argument("--benchmark", action="store_true", help="report time and allocation medians")
    args = parser.parse_args()
    jdk = resolve_jdk_bin()
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="title-match-", dir=build) as tmp:
        work = Path(tmp)
        test = Path(__file__).with_name("TvTitleMatchChecks.java")
        cp = compile_real_android_sources(work / "classes", work, [test], extra_runtime_stubs=STUBS)

        def run(mode, overrides=()):
            classpath = os.pathsep.join(map(str, [cp[1], *overrides, cp[0], *cp[2:]]))
            subprocess.run([jdk / ("java" + SUFFIX), "-Dfile.encoding=UTF-8", "-Xmx256m",
                            "-XX:TieredStopAtLevel=1", "-cp", classpath,
                            "com.cloud.movie.tv.TvTitleMatchChecks", mode,
                            str(work / "expected.bin"), str(args.benchmark).lower()],
                           check=True, cwd=work, timeout=120)

        if args.compare_base:
            base = work / "base"
            base.mkdir()
            for name in CLASSES.split():
                src = SRC / (name + ".java")
                (base / src.name).write_bytes(subprocess.check_output(
                    ["git", "show", BASE + ":" + src.relative_to(ROOT).as_posix()], cwd=ROOT))
            # Compile against the actual application classes and SDK. Stubs are runtime only.
            subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-source", "8",
                            "-target", "8", "-Xlint:-options", "-d", base, "-cp",
                            os.pathsep.join(map(str, [cp[0], *cp[2:]])), *sorted(base.glob("*.java"))],
                           check=True, cwd=work)
            run("base", [base])
        run("compare" if args.compare_base else "current")


if __name__ == "__main__":
    main()
