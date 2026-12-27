"""CT-76: real TV pairing server, preference codec and LAN journal across JVM restarts."""
from pathlib import Path
import os
import subprocess
import tempfile

from android_compile_support import resolve_jdk_bin, SUFFIX
from java_dependencies import ensure_json_jar

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/cloud/movie/tv"
jdk = resolve_jdk_bin()
jar = ensure_json_jar()

# Replace only Android, the station transport and retry scheduling. Run the actual
# manager's pairing preference codec and revoke paths without starting Android NSD.
manager = (src / "MarcoRemoteManager.java").read_text("utf8")
bridge = (src / "CloudTvLanBridge.java").read_text("utf8")


def section(text, start, end):
    i = text.index(start)
    return text[i:text.index(end, i)]


manager = """package com.cloud.movie.tv;
import android.content.SharedPreferences;
import java.util.*;
import org.json.*;
""" + section(manager, "final class MarcoRemoteManager", "    static final String KEY_FALLBACK_PW") + """
    final MainActivity a;
    final SharedPreferences remotePrefs;
    final PrefsCredentialStore credentialStore;
    MarcoRemoteServer server;
    MarcoRemoteManager(MainActivity activity) {
        a = activity;
        remotePrefs = a.getSharedPreferences(PREFS_FILE, 0);
        credentialStore = new PrefsCredentialStore(remotePrefs);
    }
""" + section(manager, "    TvPairNotes pairNotes()", "    String settingsSummary()") + section(
    manager, "    void revokeClient(", "    void registerActiveInput("
) + manager[manager.index("    private static final class PrefsCredentialStore"):]

bridge = bridge[:bridge.index("    static void retry(")] + """
    static void retry(MainActivity a) {} // Test controls the offline / reconnect boundary.
""" + section(bridge, "    static String phoneLabel(", "    static void show(") + "}\n"

prefs = """package android.content;
import java.util.*;
import java.io.*;
import java.nio.file.*;
public final class SharedPreferences {
    final Path file;
    final Map<String,Object> data = new HashMap<>();
    public boolean fail;
    public Runnable during;
    public SharedPreferences(Path file) throws Exception {
        this.file = file;
        if (Files.exists(file)) {
            Properties p = new Properties();
            try (InputStream in = Files.newInputStream(file)) { p.load(in); }
            for (String k : p.stringPropertyNames()) {
                String v = p.getProperty(k);
                data.put(k, v.equals("true") ? Boolean.TRUE : v);
            }
        }
    }
    public Map<String,Object> getAll(){return new HashMap<>(data);}
    public String getString(String k,String d){return (String)data.getOrDefault(k,d);}
    public boolean getBoolean(String k,boolean d){return (Boolean)data.getOrDefault(k,d);}
    public Editor edit(){return new Editor();}
    public final class Editor {
        final Map<String,Object> updates = new HashMap<>();
        public Editor putString(String k,String v){updates.put(k,v);return this;}
        public Editor putBoolean(String k,boolean v){updates.put(k,v);return this;}
        public Editor remove(String k){updates.put(k,null);return this;}
        public void apply(){commit();}
        public boolean commit(){
            updates.forEach((k,v)->{if(v==null)data.remove(k);else data.put(k,v);});
            Runnable event = during; during = null;
            if (event != null) event.run();
            if (fail) return false;
            Properties p = new Properties();
            data.forEach((k,v)->p.setProperty(k,v.toString()));
            try (OutputStream out = Files.newOutputStream(file)) { p.store(out, null); }
            catch (IOException e) { throw new AssertionError(e); }
            return true;
        }
    }
}
"""
looper = """package android.os;
public class Looper {
    public static Looper getMainLooper() { return null; }
    public Thread getThread() { return null; }
}
"""
with tempfile.TemporaryDirectory(prefix="tv-pair-notes-") as directory:
    work = Path(directory)
    sources = [tests / "TvPairNotesChecks.java", tests / "MarcoRemoteProtocolV1Checks.java"]
    for name, code in (("SharedPreferences", prefs), ("Looper", looper),
                       ("MarcoRemoteManager", manager), ("CloudTvLanBridge", bridge)):
        path = work / (name + ".java")
        path.write_text(code, "utf8")
        sources.append(path)
    sources.extend(src / (name + ".java") for name in (
        "MarcoRemoteCodec", "MarcoRemoteCert", "MarcoRemoteServer", "MarcoRemoteMovieModel",
        "WorkerPreferences", "TvPairNotes"))
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "--release", "8",
                    "-cp", jar, "-d", work, *sources], check=True)
    for phase in ("pair", "offline", "reconnect"):
        subprocess.run([jdk / ("java" + SUFFIX), "-Dfile.encoding=UTF-8", "-cp",
                        os.pathsep.join(map(str, (work, jar))), "com.cloud.movie.tv.TvPairNotesChecks",
                        work, phase], timeout=25, check=True)
