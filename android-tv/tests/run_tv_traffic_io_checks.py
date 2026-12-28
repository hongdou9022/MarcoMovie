"""CT-95. Exercise TV loading and details against a blocked UID counter, without Android or a network."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
SRC = Path("android-tv/src/main/java/com/cloud/movie/tv")


def between(text, first, end):
    start = text.index(first)
    return text[start:text.index(end, start)]


def probe(read, baseline):
    loading, chrome, details = (read(name) for name in ("PlaybackLoading", "PlayerChrome", "TvPlaybackDetailsDialog"))
    # Keep both production monitor bindings, reset, dialog lifecycle and MPV callbacks.
    # Exclude window layout, display, memory and FPS measurements.
    return (HOST
            .replace("// TRAFFIC", "" if baseline else
                     between(read("MainActivity"), "final TvUidTraffic uidTraffic =", ";") + ";")
            .replace("// LOADING", between(loading, "speedMonitor =", "addView(pill,"))
            .replace("// CHROME", between(chrome, "loadingSpeedMonitor =", "loadingPill.addOnAttach"))
            .replace("// RESET", between(chrome, "void resetLoadingSpeedSession()", "private Runnable pendingLight"))
            .replace("// INTERVAL", between(details, "static final long REFRESH_INTERVAL_MS", "static final String ROOT_TAG"))
            .replace("// FIELDS", between(details, "private boolean stopped;", "private static final class CardViews"))
            .replace("// INIT", "" if baseline else between(details, "uid = a.uidTraffic", "this.controls ="))
            .replace("// START", between(details, "protected void onStart()", "public boolean dispatchKeyEvent").rstrip().removesuffix("@Override"))
            .replace("// DISMISS", between(details, "d -> {\n                    stopped = true;" if baseline
                                          else "d -> {\n                    stopSampling();", "if (onClosed").split("{", 1)[1])
            .replace("// RENDER", between(details, "private void triggerSampleAndRender()", "private TvPlaybackTelemetry.HostContext collectHostContext"))
            .replace("// BASELINE", between(details, "// Real live network throughput", "// Real app process") if baseline else "")
            .replace("// SYNC", details[details.index("private static long readUidRxBytesSafe()"):].rstrip()[:-1] if baseline else ""))


STUBS = {
    "android/os/Looper": """package android.os;
public class Looper {
    public static final Thread UI = Thread.currentThread();
    public static volatile boolean wrongThread;
    public static Looper getMainLooper() { return new Looper(); }
    public static void check() {
        if (Thread.currentThread() != UI) { wrongThread = true; throw new AssertionError("off main"); }
    }
}""",
    "android/os/Process": """package android.os; public class Process { public static int myUid(){return 12345;} }""",
    "android/os/SystemClock": """package android.os;
public class SystemClock {
    public static volatile long now = 10000;
    public static long elapsedRealtime() {return now;}
}""",
    "android/os/Handler": """package android.os;
import java.util.*;
import java.util.concurrent.*;
public class Handler {
    public static final BlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
    public static final Map<Long,Runnable> timers = new HashMap<>();
    public Handler(Looper looper) {}
    public boolean post(Runnable task) { return ui.add(task); }
    public boolean postDelayed(Runnable task, long ms) {
        Looper.check();
        if (timers.put(ms, task) != null) throw new AssertionError("duplicate timer " + ms);
        return true;
    }
    public void removeCallbacks(Runnable task) { Looper.check(); timers.values().remove(task); }
    public static void fire(long ms) { timers.remove(ms).run(); }
    public static void deliver() throws Exception {
        Runnable r = ui.poll(5, TimeUnit.SECONDS);
        if (r == null) throw new AssertionError("missing main callback");
        r.run();
    }
}""",
    "android/net/TrafficStats": """package android.net;
import android.os.Looper;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public class TrafficStats {
    public static int mainCalls;
    public static final AtomicInteger reads = new AtomicInteger();
    public static volatile long rx;
    public static volatile CountDownLatch entered, release;
    public static volatile boolean bad;
    public static void block() { entered = new CountDownLatch(1); release = new CountDownLatch(1); }
    public static long getUidRxBytes(int uid) {
        if (uid != 12345) bad = true;
        if (Thread.currentThread() == Looper.UI) { mainCalls++; return rx; }
        reads.incrementAndGet();
        long value = rx;
        if (release != null) {
            entered.countDown();
            try { if (!release.await(10, TimeUnit.SECONDS)) bad = true; }
            catch (InterruptedException e) { bad = true; }
        }
        if (value == -2) throw new SecurityException("simulated");
        return value;
    }
}""",
}


HOST = r"""
package com.cloud.movie.tv;
import android.net.TrafficStats;
import static android.net.TrafficStats.*;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

class MoviePlayer {
    long engine = -1;
    boolean fail;
    String url = "https://example.invalid/video";
    int engines, telemetry;
    Runnable ready;
    long networkSpeedBytesPerSec() {
        Looper.check(); engines++;
        if (fail) throw new IllegalStateException();
        return engine;
    }
    JSONObject playbackTelemetry() {
        Looper.check(); telemetry++;
        return new JSONObject().put("media_url", url);
    }
    void refreshLiveTelemetryAsync(Runnable r) { Looper.check(); ready = r; }
}
class MpvPlayer extends MoviePlayer {}
class PlaybackControls { MoviePlayer resolved; }
class MainActivity {
    final Handler ui = new Handler(Looper.getMainLooper());
    final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    // TRAFFIC
    MoviePlayer player;
    MoviePlayer activeEpisode;
    PlaybackControls playbackControls;
    int playbackSessionId;
    boolean destroyed;
    boolean isFinishing() {return false;}
    boolean isDestroyed() {return destroyed;}
}
class View {
    int writes;
    String text;
    String getText() { Looper.check(); return text == null ? "" : text; }
    void setText(String value) { Looper.check(); writes++; text = value; }
    void post(Runnable r) { r.run(); }
    void requestFocus() {}
}
class Base {
    protected void onStart() {}
    protected void onStop() {}
    boolean isShowing() { return true; }
}
class Probe extends Base {
    final MainActivity a = new MainActivity();
    final Handler handler = a.ui;
    final View closeButton = null, speedView = new View(), loadingSpeedText = new View();
    final Object[] cardViews = {null, null, null, new Object()};
    final NetworkSpeedMonitor speedMonitor, loadingSpeedMonitor;
    // INTERVAL
    // FIELDS
    Probe() {
        // INIT
        // LOADING
        // CHROME
    }
    // RESET
    // START
    void dismiss() {
        // DISMISS
    }
    // RENDER
    // SYNC
    int samples, renders;
    String tile, row;
    TvPlaybackTelemetry.HostContext collectHostContext(JSONObject raw) {
        Looper.check(); samples++;
        TvPlaybackTelemetry.HostContext h = new TvPlaybackTelemetry.HostContext();
        long nowMs = SystemClock.elapsedRealtime();
        // BASELINE
        return h;
    }
    void renderSnapshot(TvPlaybackTelemetry.Snapshot snap) {
        renderLiveMetrics(snap.liveMetrics);
        for (TvPlaybackTelemetry.Card c : snap.cards) if (c.id == 3) bindCard(cardViews[3],c);
    }
    void renderLiveMetrics(List<TvPlaybackTelemetry.Pill> metrics) {
        Looper.check(); renders++; tile = "";
        for (TvPlaybackTelemetry.Pill pill : metrics) {
            if (pill.caption.equals("实时速率") || pill.caption.equals("传输模式")) tile = pill.value;
        }
    }
    void bindCard(Object view, TvPlaybackTelemetry.Card card) {
        Looper.check(); row = "";
        for (TvPlaybackTelemetry.Row r : card.rows) if (r.label.equals("实时速率")) row = r.value;
    }

    static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    void label(long expected) {
        check(NetworkSpeedMonitor.formatSpeedLabel(expected).equals(loadingSpeedText.text),
              "loading expected " + expected + " got " + loadingSpeedText.text);
    }
    void details(long expected) {
        String value = expected < 0 ? "" : TvPlaybackTelemetry.formatBytesPerSec(expected);
        check(value.equals(tile) && value.equals(row), "details expected " + value + " got " + tile + "/" + row);
    }
    void tick(long ms, long value) throws Exception {
        SystemClock.now += ms; rx = value; Handler.fire(ms); Handler.deliver();
    }
    void baseline() {
        speedMonitor.start(); check(mainCalls == 1, "overlay start");
        Handler.fire(600); check(mainCalls == 2, "overlay tick"); speedMonitor.stop();
        resetLoadingSpeedSession(); check(mainCalls == 3, "stopped reset");
        loadingSpeedMonitor.start(); resetLoadingSpeedSession();
        check(mainCalls == 5, "spinner start and reset");
        a.player = new MoviePlayer(); a.player.engine = 4096;
        Handler.fire(600); label(4096); check(mainCalls == 6, "engine tick"); loadingSpeedMonitor.stop();
        onStart(); check(mainCalls == 8, "dialog open");
        Handler.fire(1000); check(mainCalls == 9, "dialog tick"); onStop();
        a.activeEpisode = a.player; a.player.url = "file:///local.mp4";
        speedMonitor.start(); Handler.fire(600); speedMonitor.stop();
        onStart(); Handler.fire(1000); onStop();
        check(mainCalls == 12, "local");
        System.out.println("Baseline UI UID reads: overlay 2, spinner 4, details 3, local 3");
    }

    void rates() throws Exception {
        resetLoadingSpeedSession(); label(0);
        check(a.worker.getTaskCount() == 0, "inactive reset");
        rx = 1000; loadingSpeedMonitor.start(); label(0); Handler.deliver();
        tick(600, 3400); label(4000);  // no player yet
        a.player = new MoviePlayer(); a.player.engine = 8000;
        tick(600, 4000); label(6600);
        a.player.engine = 0; tick(600, 8200); label(2310);
        a.player.fail = true; tick(600, 8800); label(1459);
        a.player.fail = false; a.player.engine = -1;
        tick(600, 200); label(0); tick(600, 800); label(1000);
        tick(600, -1); label(0); tick(600, 2000); label(0);
        tick(600, -2); label(0); tick(600, 4000); label(0);
        tick(600, 6400); label(4000);
        loadingSpeedMonitor.stop();
        System.out.println("PASS loading baseline, engine, zero, exception, UID deltas and smoothing");
    }

    void blocked() throws Exception {
        int before = reads.get();
        a.player = new MoviePlayer(); block(); rx = 100;
        loadingSpeedMonitor.start(); loadingSpeedMonitor.start(); label(0);
        check(entered.await(5, TimeUnit.SECONDS), "worker did not enter");
        a.player.engine = 8192;
        for (int i = 0; i < 256; i++) {
            Handler.fire(600); label(8192);
            resetLoadingSpeedSession(); label(0);
            loadingSpeedMonitor.stop(); a.playbackSessionId++; loadingSpeedMonitor.start();
            onStart(); Handler.fire(1000); onStop();
        }
        a.ui.post(() -> check(release.getCount() == 1, "UI waited for UID"));
        Handler.deliver();
        check(reads.get() == before + 1 && a.worker.getQueue().isEmpty(), "UID backlog");
        int writes = loadingSpeedText.writes, visible = renders;
        a.player.engine = -1; rx = 9000;
        release.countDown(); Handler.deliver(); Handler.deliver();
        check(writes == loadingSpeedText.writes && renders == visible, "stale initial read");
        check(reads.get() == before + 2, "one fresh baseline after resets");
        tick(600, 10200); label(2000);

        // One in-flight fallback, then a newer engine reading. A pending read must still run.
        block(); rx = 200000; SystemClock.now += 600; Handler.fire(600);
        check(entered.await(5, TimeUnit.SECONDS), "blocked fallback");
        a.player.engine = 10000; Handler.fire(600); label(7200);
        writes = loadingSpeedText.writes;
        release.countDown(); Handler.deliver(); Handler.deliver();
        check(writes == loadingSpeedText.writes, "late UID replaced engine");
        a.player.engine = -1; tick(600, 200600); label(3170);

        // Reset can occur on an in-place line change before the session number advances.
        block(); rx = 300000; SystemClock.now += 600; Handler.fire(600);
        check(entered.await(5, TimeUnit.SECONDS), "blocked before reset");
        resetLoadingSpeedSession(); label(0); writes = loadingSpeedText.writes;
        rx = 350000; release.countDown(); Handler.deliver(); Handler.deliver();
        check(writes == loadingSpeedText.writes, "late value after in-place reset");
        tick(600, 351200); label(2000);

        // An already posted completion can arrive after switching without a stop/start.
        rx = 400000; SystemClock.now += 600; Handler.fire(600);
        a.playbackSessionId++; writes = loadingSpeedText.writes;
        Handler.deliver(); check(writes == loadingSpeedText.writes, "session change");
        tick(600, 500000); label(0); tick(600, 500600); label(1000);
        Handler.fire(600); loadingSpeedMonitor.stop();
        writes = loadingSpeedText.writes; Handler.deliver();
        check(writes == loadingSpeedText.writes && Handler.timers.isEmpty(), "stop");
        System.out.println("PASS blocked UID, 256 switches and reopenings, one pending read, stale results suppressed");
    }

    void dialog() throws Exception {
        a.player = new MpvPlayer(); a.player.engine = 4096;
        int before = reads.get();
        onStart(); details(4096); Runnable old = a.player.ready;
        int hostCount = samples; a.player.ready.run(); Handler.deliver();
        check(samples == hostCount && reads.get() == before + 1 && a.player.engines == 1,
              "MPV host and UID sampled once on open");
        a.player.engine = -1; tick(1000, rx + 2000); details(2734);
        int visible = renders; old.run();
        check(visible == renders, "old MPV callback");
        tick(1000, -1); details(-1); tick(1000, 100); details(-1);
        tick(1000, 2100); details(2257);
        block(); SystemClock.now += 1000; rx = 5100; Handler.fire(1000);
        check(entered.await(5, TimeUnit.SECONDS), "blocked dialog");
        old = a.player.ready; onStop(); onStart(); details(-1);
        visible = renders; old.run();
        release.countDown(); Handler.deliver(); Handler.deliver();
        check(visible == renders, "no redraw on stale reply or first sample");
        tick(1000, 8100); details(3000);
        Handler.fire(1000); a.player = new MoviePlayer(); visible = renders; Handler.deliver();
        check(visible == renders, "replaced player");
        tick(1000, 50000); details(-1); tick(1000, 56000); details(6000);
        Handler.fire(1000); dismiss(); visible = renders; Handler.deliver();
        check(visible == renders && Handler.timers.isEmpty(), "dismiss");
        onStart(); Handler.deliver();
        rx += 9000; SystemClock.now += 1000; Handler.fire(1000);
        a.destroyed = true; visible = renders; Handler.deliver();
        check(visible == renders, "destroy"); onStop(); a.destroyed = false;
        System.out.println("PASS first render, 1 Hz fallback, MPV reuse, re-open, player replacement and close");
    }

    void both() throws Exception {
        int before = reads.get();
        a.player = new MoviePlayer(); a.activeEpisode = a.player;
        a.player.url = "content://media/local"; a.player.engine = 10000;
        speedMonitor.start(); Handler.fire(600); speedMonitor.stop();
        onStart(); Handler.fire(1000); onStop();
        check(tile.equals("本地读取") && row.equals("本地文件读取")
                && speedView.text.equals(NetworkSpeedMonitor.formatSpeedLabel(0)), "local media");
        a.activeEpisode = null;
        a.playbackControls = new PlaybackControls();
        a.playbackControls.resolved = a.player; a.player.url = "file:///download.mp4";
        loadingSpeedMonitor.start(); Handler.fire(600); label(0); loadingSpeedMonitor.stop();
        check(reads.get() == before && a.worker.getTaskCount() == before && a.player.engines == 0, "local sampled");
        a.playbackControls = null;
        a.player = a.activeEpisode = new MoviePlayer();
        rx = 100; loadingSpeedMonitor.start(); Handler.deliver();
        SystemClock.now += 200; rx = 300; onStart(); Handler.deliver();
        tick(600, 1500); label(1750);
        SystemClock.now += 400; rx = 3300; Handler.fire(1000); Handler.deliver(); details(3000);
        // Both tickers ask again during a blocked read. Coalesce, timestamp at completion.
        block(); rx = 4300; Handler.fire(600);
        check(entered.await(5, TimeUnit.SECONDS), "joint read");
        Handler.fire(600); Handler.fire(1000);
        SystemClock.now += 1000; release.countDown(); Handler.deliver();
        // Last spinner observation was 1500 at t-1400. 2800 bytes / 1400 ms = 2000 B/s.
        label(1913);
        Handler.deliver();
        check(reads.get() == before + 6, "shared pending read");
        onStop(); loadingSpeedMonitor.stop();
        a.worker.shutdown();
        loadingSpeedMonitor.start(); Handler.fire(600); label(0);
        a.player.engine = 1000; Handler.fire(600); label(1000); loadingSpeedMonitor.stop();
        check(Handler.ui.isEmpty() && Handler.timers.isEmpty(), "queue not empty");
        System.out.println("PASS local media, independent time windows, shared read and worker shutdown");
    }
    public static void main(String[] args) throws Exception {
        Probe p = new Probe();
        try {
            if (Boolean.parseBoolean(args[0])) p.baseline();
            else {
                p.rates(); p.blocked(); p.dialog(); p.both();
                check(mainCalls == 0 && !bad && !Looper.wrongThread,
                      "main thread stats, off-main UI/player, wrong UID or worker timeout");
                System.out.println("PASS UI UID reads: 0");
            }
        } finally {
            if (release != null) release.countDown();
            p.a.worker.shutdownNow();
        }
    }
}
"""


def run(ref=None):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"], cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    jar = ensure_json_jar()
    sources = dict(STUBS, Probe=probe(read, bool(ref)), NetworkSpeedMonitor=read("NetworkSpeedMonitor"),
                   TvPlaybackTelemetry=read("TvPlaybackTelemetry"))
    if not ref:
        sources["TvUidTraffic"] = read("TvUidTraffic")
    with tempfile.TemporaryDirectory(dir=ROOT / "android-tv", prefix="traffic-") as tmp:
        files = []
        for name, code in sources.items():
            p = Path(tmp) / (name + ".java")
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(code, encoding="utf8")
            files.append(p)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-cp", str(jar),
                        "-d", tmp, *files], check=True, cwd=ROOT)
        subprocess.run(["java", "-cp", tmp + os.pathsep + str(jar), "com.cloud.movie.tv.Probe", str(bool(ref))],
                       check=True, cwd=ROOT, timeout=35)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="also verify pre-CT95 UI reads (570d8d6f)")
    options = parser.parse_args()
    if options.compare_ref:
        run(options.compare_ref)
    run()
