"""Pure JVM regression & adversarial checks for Android TV netdisk MKV playback and diagnostic logs."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile
import textwrap

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
JDK = resolve_jdk_bin()


def build_runtime_shims(work_dir: Path) -> Path:
    shim_src = work_dir / "shim-src"
    shim_classes = work_dir / "shim-classes"
    (shim_src / "android/net").mkdir(parents=True, exist_ok=True)
    (shim_src / "android/text").mkdir(parents=True, exist_ok=True)
    (shim_src / "android/util").mkdir(parents=True, exist_ok=True)
    shim_classes.mkdir(parents=True, exist_ok=True)

    (shim_src / "android/net/Uri.java").write_text(
        textwrap.dedent(
            """\
            package android.net;
            import java.net.URI;
            public final class Uri {
                public static final Uri EMPTY = new Uri("");
                private final String raw;
                private final URI parsed;
                private Uri(String s) {
                    this.raw = s == null ? "" : s;
                    URI u = null;
                    try { u = new URI(this.raw); } catch (Exception ignored) {}
                    this.parsed = u;
                }
                public static Uri parse(String s) { return new Uri(s); }
                public String getScheme() { return parsed != null ? parsed.getScheme() : null; }
                public String getHost() { return parsed != null ? parsed.getHost() : null; }
                public int getPort() { return parsed != null ? parsed.getPort() : -1; }
                public String getPath() { return parsed != null ? parsed.getPath() : null; }
                public String getQuery() { return parsed != null ? parsed.getQuery() : null; }
                public String getEncodedQuery() { return parsed != null ? parsed.getRawQuery() : null; }
                public String getLastPathSegment() {
                    String p = getPath();
                    if (p == null || p.isEmpty()) return null;
                    int idx = p.lastIndexOf('/');
                    return idx >= 0 ? p.substring(idx + 1) : p;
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
    (shim_src / "android/text/TextUtils.java").write_text(
        textwrap.dedent(
            """\
            package android.text;
            public final class TextUtils {
                public static boolean isEmpty(CharSequence s) { return s == null || s.length() == 0; }
                public static boolean equals(CharSequence a, CharSequence b) {
                    if (a == b) return true;
                    if (a == null || b == null || a.length() != b.length()) return false;
                    return a.toString().equals(b.toString());
                }
            }
            """
        ),
        encoding="utf-8",
    )
    (shim_src / "android/util/Log.java").write_text(
        textwrap.dedent(
            """\
            package android.util;
            public final class Log {
                public static int d(String t, String m) { return 0; }
                public static int i(String t, String m) { return 0; }
                public static int w(String t, String m) { return 0; }
                public static int w(String t, String m, Throwable e) { return 0; }
                public static int e(String t, String m) { return 0; }
                public static int e(String t, String m, Throwable e) { return 0; }
                public static String getStackTraceString(Throwable tr) { return tr == null ? "" : tr.toString(); }
            }
            """
        ),
        encoding="utf-8",
    )
    subprocess.run(
        [
            str(JDK / ("javac" + SUFFIX)),
            "-encoding",
            "UTF-8",
            "-source",
            "8",
            "-target",
            "8",
            "-Xlint:-options",
            "-d",
            str(shim_classes),
            *map(str, shim_src.rglob("*.java")),
        ],
        check=True,
    )
    return shim_classes


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="tv-netdisk-mkv-") as tmp:
        work_dir = Path(tmp)
        classes_dir = work_dir / "classes"
        runtime_cp = compile_real_android_sources(
            classes_dir=classes_dir,
            work_dir=work_dir,
            test_sources=[ROOT / "android-tv/tests/TvNetdiskMkvPlaybackChecks.java"],
        )
        shim_classes = build_runtime_shims(work_dir)
        run_cp = os.pathsep.join([str(shim_classes), *[str(p) for p in runtime_cp]])
        res = subprocess.run(
            [
                str(JDK / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.TvNetdiskMkvPlaybackChecks",
            ],
            cwd=ROOT,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if res.returncode != 0:
            if res.stdout:
                print(res.stdout.strip())
            if res.stderr:
                print(res.stderr.strip(), file=sys.stderr)
            return res.returncode
        print(res.stdout.strip())
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
