"""Exercise the phone and TV shared series journal on the JVM with no network or emulator."""

import os
from pathlib import Path
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool


TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
# An isolated test store per account, with the same immediate in-memory visibility as apply().
PREFERENCES = """
package android.content;

import java.util.HashMap;
import java.util.Map;

public final class SharedPreferences {
    private final Map<String, Object> data = new HashMap<>();
    public synchronized String getString(String key, String absent) {
        return data.containsKey(key) ? (String) data.get(key) : absent;
    }
    public synchronized long getLong(String key, long absent) {
        return data.containsKey(key) ? (Long) data.get(key) : absent;
    }
    public synchronized int getInt(String key, int absent) {
        return data.containsKey(key) ? (Integer) data.get(key) : absent;
    }
    public Editor edit() { return new Editor(); }
    public final class Editor {
        private final Map<String, Object> writes = new HashMap<>();
        public Editor putString(String key, String s) { writes.put(key, s); return this; }
        public Editor putLong(String key, long n) { writes.put(key, n); return this; }
        public Editor putInt(String key, int n) { writes.put(key, n); return this; }
        public Editor remove(String key) { writes.put(key, null); return this; }
        public void apply() { commit(); }
        public boolean commit() {
            synchronized (SharedPreferences.this) {
                for (String key : writes.keySet()) {
                    if (writes.get(key) == null) data.remove(key);
                    else data.put(key, writes.get(key));
                }
            }
            return true;
        }
    }
}
"""


def main():
    jar = ensure_json_jar()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="series-schedule-", dir=build) as directory:
        out = Path(directory)
        prefs = out / "SharedPreferences.java"
        prefs.write_text(PREFERENCES, encoding="utf-8")
        subprocess.run([
            tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
            "-Xlint:-options", "-cp", jar, "-d", out, prefs,
            ROOT / "shared/java/com/cloud/movie/schedule/SeriesSchedule.java",
            TESTS / "SeriesScheduleChecks.java"
        ], check=True)
        subprocess.run([
            tool("java"), "-Dfile.encoding=UTF-8", "-cp", str(out) + os.pathsep + str(jar),
            "com.cloud.movie.schedule.SeriesScheduleChecks"
        ], check=True, timeout=30)


if __name__ == "__main__":
    main()
