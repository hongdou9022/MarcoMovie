"""Isolated pure-JVM + loopback TCP tests for Android TV Blu-ray/DVD ISO & BDAV M2TS playback."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import textwrap

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import ensure_all_android_dep_jars, ensure_android_jar
from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
JDK = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")


def java_tool(name: str) -> str:
    if JDK:
        return str(Path(JDK) / "bin" / (name + (".exe" if os.name == "nt" else "")))
    found = shutil.which(name)
    if not found:
        raise RuntimeError("Set MARCOMOVIE_JDK or JAVA_HOME to JDK 17+")
    return found


ANDROID_JAR = ensure_android_jar()
BUILD_DIR = ROOT / "android-tv/build/tv-bluray-iso-check"
CLASSES_DIR = BUILD_DIR / "classes"
SHIM_SRC_DIR = BUILD_DIR / "shim-src"
SHIM_CLASSES_DIR = BUILD_DIR / "shim-classes"

if BUILD_DIR.exists():
    shutil.rmtree(BUILD_DIR)
CLASSES_DIR.mkdir(parents=True, exist_ok=True)
SHIM_CLASSES_DIR.mkdir(parents=True, exist_ok=True)

DEPS = [ensure_json_jar(), *ensure_all_android_dep_jars(ROOT / "android-tv/build/test-dep-classes")]
COMPILE_CP = os.pathsep.join(str(p) for p in [ANDROID_JAR, *DEPS] if p.exists())
MAIN_JAVA_ROOT = ROOT / "android-tv/src/main/java"
GENERATED_ROOT = ROOT / "android-tv/build/generated"
if not GENERATED_ROOT.exists():
    GENERATED_ROOT = BUILD_DIR / "generated-stub"
    r_java = GENERATED_ROOT / "com/pilipala/marcomovie/R.java"
    r_java.parent.mkdir(parents=True, exist_ok=True)
    r_java.write_text(
        textwrap.dedent(
            """\
            package com.pilipala.marcomovie;
            public final class R {
                public static final class color {
                    public static final int window_background = 1;
                }
                public static final class dimen {
                    public static final int tv_start_brand_width = 2;
                    public static final int tv_start_brand_height = 3;
                }
                public static final class drawable {
                    public static final int logo_mark = 4;
                    public static final int tv_start_brand = 5;
                    public static final int mm_brand_horizontal = 6;
                    public static final int tv_setup_brand_lockup = 7;
                    public static final int tv_setup_cinema_source = 8;
                    public static final int tv_setup_cinema_welcome = 9;
                    public static final int tmdb_attribution = 10;
                    public static final int official_donate_wechat = 11;
                    public static final int official_donate_alipay = 12;
                }
                public static final class id {
                    public static final int focus_motion = 13;
                    public static final int marco_owned_tv_window = 14;
                }
                public static final class mipmap {
                    public static final int ic_launcher = 15;
                }
                public static final class style {
                    public static final int AppTheme = 16;
                    public static final int MarcoAlertDialogTheme = 17;
                }
            }
            """
        ),
        encoding="utf-8",
    )

SOURCE_PATHS = [MAIN_JAVA_ROOT, ROOT / "shared/java", GENERATED_ROOT]
SOURCEPATH_ARG = os.pathsep.join(str(p) for p in SOURCE_PATHS if p.exists())

TARGET_SOURCES = [
    MAIN_JAVA_ROOT / "com/pilipala/marcomovie/ProxyAddress.java",
    MAIN_JAVA_ROOT / "com/pilipala/marcomovie/BlurayIsoProxy.java",
    MAIN_JAVA_ROOT / "com/pilipala/marcomovie/BdavM2tsExtractor.java",
    MAIN_JAVA_ROOT / "com/pilipala/marcomovie/MediaDiskCache.java",
    MAIN_JAVA_ROOT / "com/pilipala/marcomovie/MoviePlayer.java",
    MAIN_JAVA_ROOT / "com/pilipala/marcomovie/PlaybackController.java",
    MAIN_JAVA_ROOT / "com/pilipala/marcomovie/MainActivity.java",
    ROOT / "android-tv/tests/TvBlurayIsoChecks.java",
]

subprocess.run(
    [
        java_tool("javac"),
        "-encoding",
        "UTF-8",
        "-source",
        "8",
        "-target",
        "8",
        "-Xlint:-options",
        "-cp",
        COMPILE_CP,
        "-sourcepath",
        SOURCEPATH_ARG,
        "-d",
        str(CLASSES_DIR),
        *map(str, TARGET_SOURCES),
    ],
    check=True,
)

# Minimal desktop JVM shims for android.util.Log & android.net.Uri used by Media3 & AppLog
(SHIM_SRC_DIR / "android/util").mkdir(parents=True, exist_ok=True)
(SHIM_SRC_DIR / "android/net").mkdir(parents=True, exist_ok=True)
(SHIM_SRC_DIR / "android/util/Log.java").write_text(
    textwrap.dedent(
        """\
        package android.util;
        public final class Log {
            public static int d(String t, String m) { return 0; }
            public static int i(String t, String m) { return 0; }
            public static int w(String t, String m) { return 0; }
            public static int w(String t, String m, Throwable tr) { return 0; }
            public static int e(String t, String m) { return 0; }
            public static int e(String t, String m, Throwable tr) { return 0; }
        }
        """
    ),
    encoding="utf-8",
)
(SHIM_SRC_DIR / "android/net/Uri.java").write_text(
    textwrap.dedent(
        """\
        package android.net;
        import java.net.URI;
        public final class Uri {
            public static final Uri EMPTY = new Uri("");
            private final String raw;
            private Uri(String raw) { this.raw = raw == null ? "" : raw; }
            public static Uri parse(String s) { return new Uri(s); }
            public String getPath() {
                try { return URI.create(raw).getPath(); } catch (Exception e) { return raw; }
            }
            public String getLastPathSegment() {
                String p = getPath();
                if (p == null || p.isEmpty()) return null;
                int slash = p.lastIndexOf('/');
                return slash >= 0 ? p.substring(slash + 1) : p;
            }
            public String getScheme() {
                try { return URI.create(raw).getScheme(); } catch (Exception e) { return null; }
            }
            public String getHost() {
                try { return URI.create(raw).getHost(); } catch (Exception e) { return null; }
            }
            public String getQuery() {
                try { return URI.create(raw).getQuery(); } catch (Exception e) { return null; }
            }
            @Override public String toString() { return raw; }
            @Override public boolean equals(Object o) {
                return o instanceof Uri && raw.equals(((Uri) o).raw);
            }
            @Override public int hashCode() { return raw.hashCode(); }
        }
        """
    ),
    encoding="utf-8",
)
(SHIM_SRC_DIR / "android/text").mkdir(parents=True, exist_ok=True)
(SHIM_SRC_DIR / "android/text/TextUtils.java").write_text(
    textwrap.dedent(
        """\
        package android.text;
        public final class TextUtils {
            public static boolean isEmpty(CharSequence str) {
                return str == null || str.length() == 0;
            }
        }
        """
    ),
    encoding="utf-8",
)

(SHIM_SRC_DIR / "android/util/SparseArray.java").write_text(
    textwrap.dedent(
        """\
        package android.util;
        import java.util.TreeMap;
        public class SparseArray<E> implements Cloneable {
            private final TreeMap<Integer, E> map = new TreeMap<>();
            public SparseArray() {}
            public SparseArray(int initialCapacity) {}
            public void put(int key, E value) { map.put(key, value); }
            public void append(int key, E value) { map.put(key, value); }
            public E get(int key) { return map.get(key); }
            public E get(int key, E valueIfKeyNotFound) {
                return map.containsKey(key) ? map.get(key) : valueIfKeyNotFound;
            }
            public void remove(int key) { map.remove(key); }
            public void delete(int key) { map.remove(key); }
            public void clear() { map.clear(); }
            public int size() { return map.size(); }
            public int keyAt(int index) {
                int i = 0;
                for (Integer k : map.keySet()) if (i++ == index) return k;
                throw new IndexOutOfBoundsException();
            }
            public E valueAt(int index) {
                int i = 0;
                for (E v : map.values()) if (i++ == index) return v;
                throw new IndexOutOfBoundsException();
            }
            public int indexOfKey(int key) {
                int i = 0;
                for (Integer k : map.keySet()) {
                    if (k == key) return i;
                    i++;
                }
                return -1;
            }
        }
        """
    ),
    encoding="utf-8",
)
(SHIM_SRC_DIR / "android/util/SparseBooleanArray.java").write_text(
    textwrap.dedent(
        """\
        package android.util;
        import java.util.TreeMap;
        public class SparseBooleanArray implements Cloneable {
            private final TreeMap<Integer, Boolean> map = new TreeMap<>();
            public SparseBooleanArray() {}
            public SparseBooleanArray(int initialCapacity) {}
            public void put(int key, boolean value) { map.put(key, value); }
            public void append(int key, boolean value) { map.put(key, value); }
            public boolean get(int key) { return get(key, false); }
            public boolean get(int key, boolean def) {
                Boolean v = map.get(key);
                return v != null ? v : def;
            }
            public void delete(int key) { map.remove(key); }
            public void clear() { map.clear(); }
            public int size() { return map.size(); }
            public int keyAt(int index) {
                int i = 0;
                for (Integer k : map.keySet()) if (i++ == index) return k;
                throw new IndexOutOfBoundsException();
            }
            public boolean valueAt(int index) {
                int i = 0;
                for (Boolean v : map.values()) if (i++ == index) return v;
                throw new IndexOutOfBoundsException();
            }
            public int indexOfKey(int key) {
                int i = 0;
                for (Integer k : map.keySet()) {
                    if (k == key) return i;
                    i++;
                }
                return -1;
            }
        }
        """
    ),
    encoding="utf-8",
)
(SHIM_SRC_DIR / "android/util/SparseIntArray.java").write_text(
    textwrap.dedent(
        """\
        package android.util;
        import java.util.TreeMap;
        public class SparseIntArray implements Cloneable {
            private final TreeMap<Integer, Integer> map = new TreeMap<>();
            public SparseIntArray() {}
            public SparseIntArray(int initialCapacity) {}
            public void put(int key, int value) { map.put(key, value); }
            public void append(int key, int value) { map.put(key, value); }
            public int get(int key) { return get(key, 0); }
            public int get(int key, int def) {
                Integer v = map.get(key);
                return v != null ? v : def;
            }
            public void delete(int key) { map.remove(key); }
            public void clear() { map.clear(); }
            public int size() { return map.size(); }
            public int keyAt(int index) {
                int i = 0;
                for (Integer k : map.keySet()) if (i++ == index) return k;
                throw new IndexOutOfBoundsException();
            }
            public int valueAt(int index) {
                int i = 0;
                for (Integer v : map.values()) if (i++ == index) return v;
                throw new IndexOutOfBoundsException();
            }
            public int indexOfKey(int key) {
                int i = 0;
                for (Integer k : map.keySet()) {
                    if (k == key) return i;
                    i++;
                }
                return -1;
            }
        }
        """
    ),
    encoding="utf-8",
)

subprocess.run(
    [
        java_tool("javac"),
        "-encoding",
        "UTF-8",
        "-source",
        "8",
        "-target",
        "8",
        "-Xlint:-options",
        "-d",
        str(SHIM_CLASSES_DIR),
        str(SHIM_SRC_DIR / "android/util/Log.java"),
        str(SHIM_SRC_DIR / "android/util/SparseArray.java"),
        str(SHIM_SRC_DIR / "android/util/SparseBooleanArray.java"),
        str(SHIM_SRC_DIR / "android/util/SparseIntArray.java"),
        str(SHIM_SRC_DIR / "android/net/Uri.java"),
        str(SHIM_SRC_DIR / "android/text/TextUtils.java"),
    ],
    check=True,
)

RUNTIME_CP = os.pathsep.join(
    str(p) for p in [SHIM_CLASSES_DIR, CLASSES_DIR, *DEPS, ANDROID_JAR] if p.exists()
)
subprocess.run(
    [java_tool("java"), "-cp", RUNTIME_CP, "com.pilipala.marcomovie.TvBlurayIsoChecks"],
    check=True,
)
