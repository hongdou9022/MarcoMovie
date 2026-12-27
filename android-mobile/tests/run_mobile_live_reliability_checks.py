"""CT-42 / CT-47 host checks against the real mobile/tablet Android sources; no device or media playback."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
CHECKS = ("MobileLiveWebsiteChecks", "MobileLiveRefreshChecks", "MobileLiveEpgSessionChecks", "MobileLiveCatalogRecoveryChecks")
CACHE_STUB = """package android.app;
public class Activity extends android.view.ContextThemeWrapper {
    @Override public android.content.Context getApplicationContext() { return this; }
    @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
        return com.cloud.movie.MobileLiveWebsiteChecks.preferences(name);
    }
    public boolean isFinishing() { return false; }
    public android.view.View getCurrentFocus() { return null; }
    public java.io.File getCacheDir() { return new java.io.File(System.getProperty("live.cache")); }
}
"""


def main():
    temp_root = ROOT / "android-mobile/build/test-temp"
    temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct42-live-", dir=temp_root) as tmp:
        work_dir = Path(tmp)
        runtime_cp = compile_real_android_sources(
            classes_dir=work_dir / "classes",
            extra_runtime_stubs={
                "android/app/Activity.java": CACHE_STUB,
                "android/util/Log.java": """package android.util;
public final class Log {
    public static final java.util.List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
    public static boolean isLoggable(String tag, int level) {
        return "CloudTVLive".equals(tag) && level == 3 && Boolean.getBoolean("ct60.mobile");
    }
    public static int d(String tag, String event) {
        if ("CloudTVLive".equals(tag)) events.add(event);
        return 0;
    }
}
""",
                "android/os/Handler.java": """package android.os;
public class Handler {
    public boolean post(Runnable work) { work.run(); return true; }
}
""",
            },
            work_dir=work_dir,
            test_sources=[ROOT / f"android-mobile/tests/{name}.java" for name in CHECKS],
        )
        for name in CHECKS:
            subprocess.run(
                [str(resolve_jdk_bin() / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", f"-Dlive.cache={work_dir}", "-cp",
                 os.pathsep.join(str(path) for path in runtime_cp), "com.cloud.movie." + name, str(ROOT)],
                cwd=ROOT,
                check=True,
            )


if __name__ == "__main__":
    main()
