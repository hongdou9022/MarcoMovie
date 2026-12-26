"""Run the production TV QR controller against a virtual UI clock and controlled I/O."""
from pathlib import Path
import os
import subprocess
import tempfile

TEST = Path(__file__).resolve().parent
SRC = TEST.parent / "src/main/java/com/cloud/movie/tv"
JDK = Path(os.environ.get("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"

# post() enqueues even when called from the UI, as the Android Handler does.
android = {
    "graphics/Bitmap": """public class Bitmap {
    public final String content;
    public Bitmap(String text) { content=text; }
}""",
    "widget/ImageView": """public class ImageView {
    public android.graphics.Bitmap bitmap;
    public void setImageBitmap(android.graphics.Bitmap value) { android.os.Looper.ui(); bitmap=value; }
    public void setImageDrawable(Object ignored) { android.os.Looper.ui(); bitmap=null; }
}""",
    "widget/TextView": """public class TextView {
    public String text="";
    public void setText(String value) { android.os.Looper.ui(); text=value; }
}""",
    "os/Looper": """public final class Looper {
    private static final Thread main=Thread.currentThread();
    public static Looper getMainLooper() { return new Looper(); }
    public static void ui() { if (Thread.currentThread()!=main) throw new AssertionError("off-UI update"); }
    public static void worker() { if (Thread.currentThread()==main) throw new AssertionError("UI thread I/O"); }
}""",
    "os/SystemClock": """public final class SystemClock {
    private static volatile long now;
    public static long elapsedRealtime() { return now; }
    public static void advance(long ms) { Looper.ui(); now+=ms; }
}""",
    "os/Handler": """import java.util.ArrayList;
public class Handler {
    private static final ArrayList<Job> pending=new ArrayList<>();
    static class Job {
        final Handler owner;
        final Runnable task;
        final long due;
        Job(Handler h,Runnable r,long ms) { owner=h; task=r; due=SystemClock.elapsedRealtime()+ms; }
    }
    public Handler(Looper looper) {}
    public boolean post(Runnable r) { return postDelayed(r,0); }
    public boolean postDelayed(Runnable r,long ms) {
        synchronized (pending) { pending.add(new Job(this,r,ms)); return true; }
    }
    public void removeCallbacks(Runnable r) {
        synchronized (pending) { pending.removeIf(j->j.owner==this && j.task==r); }
    }
    public void removeCallbacksAndMessages(Object token) {
        synchronized (pending) { pending.removeIf(j->j.owner==this); }
    }
    public static int count() { synchronized (pending) { return pending.size(); } }
    public static boolean dispatch() {
        Looper.ui();
        Job next=null;
        synchronized (pending) {
            for (Job j:pending) if(j.due<=SystemClock.elapsedRealtime() &&
                    (next==null || j.due<next.due)) next=j;
            if (next==null) return false;
            pending.remove(next);
        }
        next.task.run();
        return true;
    }
}"""
}

with tempfile.TemporaryDirectory(prefix="tv-qr-lifecycle-") as tmp:
    sources = [SRC / "TvQrLogin.java", SRC / "TvAccountOrigin.java", TEST / "TvQrLifecycleChecks.java"]
    for name, body in android.items():
        path = Path(tmp) / "android" / (name + ".java")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"package android.{path.parent.name};\n{body}\n", encoding="utf-8")
        sources.append(path)
    subprocess.run([JDK / "javac", "-encoding", "UTF-8", "--release", "8", "-d", tmp,
                    *map(str, sources)], check=True)
    subprocess.run([JDK / "java", "-Dfile.encoding=UTF-8", "-cp", tmp,
                    "com.cloud.movie.tv.TvQrLifecycleChecks"], check=True, timeout=40)

activity = (SRC / "MainActivity.java").read_text(encoding="utf-8")
page = (SRC / "TvAccountPage.java").read_text(encoding="utf-8")
assert "tvLogin.suspend()" in activity.split("protected void onStop()", 1)[1].split("super.onStop()", 1)[0]
resume = activity.split("protected void onResume()", 1)[1].split("protected void onPause()", 1)[0]
assert resume.index("foreground = true") < resume.index("tvLogin.resume()")
stop = page.split("protected void onStop()", 1)[1].split("super.onStop()", 1)[0]
assert "qrLogin.stop()" in stop and "manualLogin.cancel()" in stop
changed = page.split("url.addTextChangedListener(", 1)[1].split("action(refresh,", 1)[0]
assert "qrLogin.usesWebsite()" in changed and "qrLogin.stop()" in changed
assert 'qrLogin.start("")' in page.split("refresh.requestFocus();", 1)[1].split("private int ink", 1)[0]
print("PASS TV sign-in page and activity lifecycle wiring")
