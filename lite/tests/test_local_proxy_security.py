"""Run the real Lite loopback server on a JVM with isolated synthetic callback stubs."""
from pathlib import Path
import tempfile
import os
import subprocess

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "lite/src/main/java"

def main():
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        context = root / "Context.java"
        context.write_text("package android.content; public class Context { public Context getApplicationContext(){return this;} }")
        engine = root / "LiteCspEngine.java"
        engine.write_text("""package com.pilipala.marcomovie.lite;
import android.content.Context; import java.util.*;
public final class LiteCspEngine {
    static int proxyCalls; static int actionCalls;
    public static Object[] invokeProxy(Context c, Map<String,String> params) {
        proxyCalls++;
        Map<String,String> headers = new HashMap<String,String>();
        headers.put("Access-Control-Allow-Origin","*");
        return new Object[]{206,"text/plain","abc",headers};
    }
    public static void onPluginDanmaku(String path) { actionCalls++; }
}""")
        jdk = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")
        compiler = str(Path(jdk) / "bin" / ("javac.exe" if os.name == "nt" else "javac")) if jdk else "javac"
        java = str(Path(jdk) / "bin" / ("java.exe" if os.name == "nt" else "java")) if jdk else "java"
        subprocess.run([compiler, "-source", "8", "-target", "8", "-d", tmp,
            str(context), str(engine),
            str(SRC / "com/pilipala/marcomovie/lite/LiteLocalProxy.java"),
            str(SRC / "com/github/catvod/Proxy.java"),
            str(ROOT / "lite/tests/LiteLocalProxySecurityChecks.java")], check=True)
        subprocess.run([java, "-cp", tmp, "com.pilipala.marcomovie.lite.LiteLocalProxySecurityChecks"], check=True)

if __name__ == "__main__":
    main()
