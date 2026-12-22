#!/usr/bin/env python3
"""Permanent offline regression for Round 14 Android TV fixes:
1. Home fast horizontal focus fluency & Hero fixed-slot layout isolation.
2. Search state restoration (completed, in-progress, memory-reclaimed) & hint copy separation.
3. Live channel memory across in-player switching (including MPV vo-configured) & upgrade migration.
4. Sanitized DoH / resolver failure diagnostics over real local loopback sockets.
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
    with tempfile.TemporaryDirectory(prefix="tv-round14-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvRound14Checks.java"],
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
                "com.cloud.movie.tv.TvRound14Checks",
            ],
            cwd=str(ROOT),
            check=True,
        )


if __name__ == "__main__":
    main()
