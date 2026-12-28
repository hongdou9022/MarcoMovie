"""Verification runner for Android Mobile 2026 user feedback regressions (Module Manager, Bilibili session reliability, small-window inline player gestures & SeekBar drag, MPV/EXO engine consistency, and Blu-ray ISO Dual-Layer Dolby Vision Profile 7 -> 8.1)."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
MOBILE_SRC = ROOT / "android-mobile/src/main/java/com/pilipala/marcomovie"
JDK = resolve_jdk_bin()

RUNTIME_SHIMS = {
    "android/os/SystemClock.java": (
        "package android.os;\n"
        "public final class SystemClock {\n"
        "    public static long elapsedRealtime() { return System.nanoTime() / 1_000_000L; }\n"
        "    public static long uptimeMillis() { return System.nanoTime() / 1_000_000L; }\n"
        "}\n"
    ),
    "android/util/Log.java": (
        "package android.util;\n"
        "public final class Log {\n"
        "    public static int d(String t, String m) { return 0; }\n"
        "    public static int i(String t, String m) { return 0; }\n"
        "    public static int w(String t, String m) { return 0; }\n"
        "    public static int w(String t, String m, Throwable e) { return 0; }\n"
        "    public static int e(String t, String m) { return 0; }\n"
        "    public static int e(String t, String m, Throwable e) { return 0; }\n"
        "}\n"
    ),
    "android/text/TextUtils.java": (
        "package android.text;\n"
        "public final class TextUtils {\n"
        "    public static boolean isEmpty(CharSequence s) { return s == null || s.length() == 0; }\n"
        "    public static boolean equals(CharSequence a, CharSequence b) {\n"
        "        if (a == b) return true;\n"
        "        if (a == null || b == null || a.length() != b.length()) return false;\n"
        "        return a.toString().equals(b.toString());\n"
        "    }\n"
        "}\n"
    ),
    "android/util/SparseBooleanArray.java": (
        "package android.util;\n"
        "import java.util.*;\n"
        "public class SparseBooleanArray {\n"
        "    private final TreeMap<Integer, Boolean> m = new TreeMap<>();\n"
        "    public SparseBooleanArray() {}\n"
        "    public SparseBooleanArray(int c) {}\n"
        "    public boolean get(int k) { return get(k, false); }\n"
        "    public boolean get(int k, boolean d) { Boolean v = m.get(k); return v == null ? d : v; }\n"
        "    public void put(int k, boolean v) { m.put(k, v); }\n"
        "    public void append(int k, boolean v) { m.put(k, v); }\n"
        "    public void delete(int k) { m.remove(k); }\n"
        "    public void clear() { m.clear(); }\n"
        "    public int size() { return m.size(); }\n"
        "    public int keyAt(int i) { return new ArrayList<>(m.keySet()).get(i); }\n"
        "    public boolean valueAt(int i) { return new ArrayList<>(m.values()).get(i); }\n"
        "    public int indexOfKey(int k) { return new ArrayList<>(m.keySet()).indexOf(k); }\n"
        "}\n"
    ),
    "android/util/SparseIntArray.java": (
        "package android.util;\n"
        "import java.util.*;\n"
        "public class SparseIntArray {\n"
        "    private final TreeMap<Integer, Integer> m = new TreeMap<>();\n"
        "    public SparseIntArray() {}\n"
        "    public SparseIntArray(int c) {}\n"
        "    public int get(int k) { return get(k, 0); }\n"
        "    public int get(int k, int d) { Integer v = m.get(k); return v == null ? d : v; }\n"
        "    public void put(int k, int v) { m.put(k, v); }\n"
        "    public void append(int k, int v) { m.put(k, v); }\n"
        "    public void delete(int k) { m.remove(k); }\n"
        "    public void clear() { m.clear(); }\n"
        "    public int size() { return m.size(); }\n"
        "    public int keyAt(int i) { return new ArrayList<>(m.keySet()).get(i); }\n"
        "    public int valueAt(int i) { return new ArrayList<>(m.values()).get(i); }\n"
        "    public int indexOfKey(int k) { return new ArrayList<>(m.keySet()).indexOf(k); }\n"
        "}\n"
    ),
    "android/util/SparseArray.java": (
        "package android.util;\n"
        "import java.util.*;\n"
        "public class SparseArray<E> {\n"
        "    private final TreeMap<Integer, E> m = new TreeMap<>();\n"
        "    public SparseArray() {}\n"
        "    public SparseArray(int c) {}\n"
        "    public E get(int k) { return get(k, null); }\n"
        "    public E get(int k, E d) { return m.containsKey(k) ? m.get(k) : d; }\n"
        "    public void put(int k, E v) { m.put(k, v); }\n"
        "    public void append(int k, E v) { m.put(k, v); }\n"
        "    public void delete(int k) { m.remove(k); }\n"
        "    public void remove(int k) { m.remove(k); }\n"
        "    public void removeAt(int i) { m.remove(keyAt(i)); }\n"
        "    public void clear() { m.clear(); }\n"
        "    public int size() { return m.size(); }\n"
        "    public int keyAt(int i) { return new ArrayList<>(m.keySet()).get(i); }\n"
        "    public E valueAt(int i) { return new ArrayList<>(m.values()).get(i); }\n"
        "    public int indexOfKey(int k) { return new ArrayList<>(m.keySet()).indexOf(k); }\n"
        "}\n"
    ),
    "android/net/Uri.java": (
        "package android.net;\n"
        "public class Uri {\n"
        "    private final String raw;\n"
        "    private Uri(String raw) { this.raw = raw == null ? \"\" : raw; }\n"
        "    public static Uri parse(String s) { return new Uri(s); }\n"
        "    public String getScheme() {\n"
        "        int i = raw.indexOf(':');\n"
        "        return i > 0 ? raw.substring(0, i) : null;\n"
        "    }\n"
        "    public String getHost() {\n"
        "        try { return new java.net.URI(raw).getHost(); } catch (Exception e) { return null; }\n"
        "    }\n"
        "    public String getPath() {\n"
        "        try { return new java.net.URI(raw).getPath(); } catch (Exception e) { return \"\"; }\n"
        "    }\n"
        "    @Override public String toString() { return raw; }\n"
        "}\n"
    ),
}

with tempfile.TemporaryDirectory(prefix="mobile-user-feedbacks-2026-") as tmp:
    work_dir = Path(tmp)
    classes_dir = work_dir / "classes"
    runtime_cp = compile_real_android_sources(
        classes_dir=classes_dir,
        work_dir=work_dir,
        test_sources=[ROOT / "android-mobile/tests/MobileUserFeedbacks2026Checks.java"],
    )
    shim_src_dir = work_dir / "shim-src"
    shim_cls_dir = work_dir / "shim-classes"
    shim_cls_dir.mkdir(parents=True, exist_ok=True)
    shim_files = []
    for rel, code in RUNTIME_SHIMS.items():
        fp = shim_src_dir / rel
        fp.parent.mkdir(parents=True, exist_ok=True)
        fp.write_text(code, encoding="utf-8")
        shim_files.append(str(fp))
    subprocess.run(
        [
            str(JDK / ("javac" + SUFFIX)),
            "-encoding",
            "UTF-8",
            "-d",
            str(shim_cls_dir),
            *shim_files,
        ],
        cwd=ROOT,
        check=True,
    )
    full_cp = [str(shim_cls_dir), *(str(p) for p in runtime_cp)]
    subprocess.run(
        [
            str(JDK / ("java" + SUFFIX)),
            "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8",
            "-cp",
            os.pathsep.join(full_cp),
            "com.pilipala.marcomovie.MobileUserFeedbacks2026Checks",
            str(MOBILE_SRC),
        ],
        cwd=ROOT,
        check=True,
    )
