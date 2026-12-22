#!/usr/bin/env python3
"""Permanent offline regression for Round 16 Android TV fixes:
1. Continuous wide horizontal scroll: idempotent HeroCrossfadeDrawable, linear-fraction terminal
   gate (preventing decelerate 3-frame 60fps bursts), true-VSYNC pacer draw stamps, and odd-frame
   HomeAmbient completion alignment.
2. Short horizontal scroll P99 slow frames: async TvClearLogoResolver disk index (zero UI-thread
   eMMC stat), offscreen Hero text-block deferral while scrolled to shelves, Hero+Logo & Hero+Backfill
   upload staggering, and CalligraphyTitleView layout/shader caching.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]


def main() -> None:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-round16-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvRound16Checks.java"],
            extra_runtime_stubs={
                "android/util/LruCache.java": """package android.util;
import java.util.LinkedHashMap;
public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>();
    public LruCache(int maxSize) {}
    public synchronized V get(K key) { return map.get(key); }
    public synchronized V put(K key, V value) { return map.put(key, value); }
    public synchronized V remove(K key) { return map.remove(key); }
    public synchronized void evictAll() { map.clear(); }
}
"""
            },
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvRound16Checks",
            ],
            cwd=str(ROOT),
            check=True,
        )


if __name__ == "__main__":
    main()
