"""Replay RefreshEvent and the production plugin bridge. No Android device or real plugin."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from java_dependencies import ensure_json_jar

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parent
SRC = ROOT / "src/main/java/com/cloud/movie"
BIN = Path(os.environ.get("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"

HOST = r"""
package com.cloud.movie;

import com.fongmi.android.tv.event.RefreshEvent;
import java.util.*;
import org.json.*;

class MainActivity {
    static MainActivity activeActivity;
    PlaybackControls playbackControls;
    MobileInlinePlayer inlinePlayer;
    final Queue<Runnable> work = new java.util.concurrent.ConcurrentLinkedQueue<>();
    MainActivity ui = this, mobileDanmu = this;
    void post(Runnable r) { work.add(r); }
    void flush() { while (!work.isEmpty()) work.remove().run(); }
    boolean isFinishing() { return false; }
    boolean isDestroyed() { return destroyed; }
    boolean destroyed, switchingPrivacy, manual, automatic;
    boolean bound(Object... args) { return manual; }
    boolean keepAutomatic(Object... args) { return automatic; }
    Cms.Episode activeEpisode = new Cms.Episode();
    Object playbackLoading;
    /* OWNER */
}
class Cms { static class Episode { JSONObject media = new JSONObject(); } }
class CloudTvSession {
    static final CloudTvSession current = new CloudTvSession();
    long epoch;
    static CloudTvSession get(MainActivity a) { return current; }
    long generation() { return epoch; }
}
interface SourceEngine { String player(String flag, String id) throws Exception; }
class LocalProxy { static String rewrite(String path) { return ProxyAddress.rewrite(path); } }
class MediaOptions { /* EXTRACT */ }
class MobileDanmuPlayback {
    static boolean visible(Object cfg) { return true; }
    static void trace(String text) {}
}
class DanmuSettingsPanel { static Object loadConfig(MainActivity a, boolean tv) { return null; } }
class PlaybackControls {
    final MainActivity a;
    final Cms.Episode resolved;
    Object site, video, danmuSegmentCache;
    boolean localDanmuSelected, danmakuLoaded;
    int loads;
    PlaybackControls(MainActivity host, Cms.Episode result) { a = host; resolved = result; }
    boolean hasDanmuBinding() { return a.manual; }
    Cms.Episode danmuEpisode() { return a.activeEpisode; }
    void closeSegmentedDanmuSession() {}
    void loadDanmakuCandidateChain(List<String> urls, int i, boolean user) { loads++; }
    /* FULL */
}
class MobileInlinePlayer {
    final MainActivity a;
    final Cms.Episode rawEpisode, resolvedEpisode;
    MobileInlinePlayer player = this, danmu = this;
    Object site, video;
    boolean closed, prepared = true;
    int loads;
    MobileInlinePlayer(MainActivity host, Cms.Episode result) {
        a = host; rawEpisode = a.activeEpisode; resolvedEpisode = result;
    }
    int getCurrentPosition() { return 1; }
    boolean playingAutomatic(Object... args) { return a.automatic; }
    void attachInlineDanmu(int pos) { loads++; }
    /* INLINE */
}
class PushCheck {
    static final String FIRST = "https://fixture.invalid/a.xml", SECOND = "https://fixture.invalid/b.xml";
    static int checks;
    static void check(boolean ok) { checks++; if (!ok) throw new AssertionError("case " + checks); }
    static String url(Cms.Episode result) { return result.media.optString("danmaku"); }
    /* CHECKS */
}
"""

OLD = r"""
    public static void main(String[] args) {
        MainActivity a = MainActivity.activeActivity = new MainActivity();
        Cms.Episode first = new Cms.Episode(), second = new Cms.Episode();
        a.playbackControls = new PlaybackControls(a, first);
        RefreshEvent.danmaku(FIRST);
        a.flush();
        check(url(first).equals(FIRST));
        a.activeEpisode = new Cms.Episode();
        a.playbackControls = new PlaybackControls(a, second);
        boolean replay = FIRST.equals(CspEngine.consumeRecentPluginDanmaku(120000L));
        a.activeEpisode = first;
        a.playbackControls = new PlaybackControls(a, first);
        RefreshEvent.danmaku(FIRST);
        a.activeEpisode = new Cms.Episode();
        a.playbackControls = null;
        a.inlinePlayer = new MobileInlinePlayer(a, second);
        a.flush();
        boolean queued = FIRST.equals(url(second));
        boolean inline = FIRST.equals(CspEngine.consumeRecentPluginDanmaku(30000L));
        System.out.println("old A reached B: fullscreen=" + replay + " inline=" + inline + " posted=" + queued);
        check(replay && inline && queued);
    }
"""

CURRENT = r"""
    static Thread child(MobilePluginDanmaku owner, String url) throws Exception {
        Thread[] producer = new Thread[1];
        owner.resolve((flag,id) -> {
            producer[0] = new Thread(() -> RefreshEvent.danmaku(url));
            return "{}";
        }, "line", "same-id");
        return producer[0];
    }
    static void fire(Thread thread) throws Exception { thread.start(); thread.join(); }
    public static void main(String[] args) throws Exception {
        MainActivity a = MainActivity.activeActivity = new MainActivity();
        Cms.Episode first = new Cms.Episode(), second = new Cms.Episode();
        MobilePluginDanmaku one = new MobilePluginDanmaku(a, 0);
        one.resolve((flag,id) -> { RefreshEvent.danmaku(" " + FIRST + " "); return "{}"; }, "", "A");
        a.flush();
        check(url(first).isEmpty());
        one.bind(a.activeEpisode, first);
        check(url(first).equals(FIRST) && url(a.activeEpisode).isEmpty());
        a.playbackControls = new PlaybackControls(a, first);
        Thread late = child(one, FIRST);
        fire(child(one, FIRST)); // posted before the switch, drained after it
        a.activeEpisode = new Cms.Episode();
        MobilePluginDanmaku two = new MobilePluginDanmaku(a, 0);
        two.bind(a.activeEpisode, second);
        a.playbackControls = null;
        a.inlinePlayer = new MobileInlinePlayer(a, second);
        a.flush();
        check(url(second).isEmpty() && a.inlinePlayer.loads == 0);
        fire(late); // callback first enters RefreshEvent after B is playing
        RefreshEvent.danmaku(FIRST); // no request on the reused resolver thread
        fire(new Thread(() -> RefreshEvent.danmaku(FIRST))); // untagged proxy or existing pool
        a.flush();
        check(url(second).isEmpty() && a.inlinePlayer.loads == 0);
        fire(child(two, SECOND)); a.flush();
        check(url(second).equals(SECOND) && a.inlinePlayer.loads == 1);
        check(second.media.getJSONArray("danmakuList").getString(0).equals(SECOND));
        fire(child(one, FIRST)); a.flush();
        check(url(second).equals(SECOND) && a.inlinePlayer.loads == 1);
        a.manual = true;
        fire(child(two, SECOND + "?manual")); a.flush();
        check(a.inlinePlayer.loads == 1);
        a.manual = false;
        fire(child(two, SECOND + "?handoff"));
        a.inlinePlayer = null;
        a.playbackControls = new PlaybackControls(a, second);
        a.flush();
        check(a.playbackControls.loads == 1 && url(second).endsWith("?handoff"));
        a.playbackControls.localDanmuSelected = true;
        fire(child(two, SECOND + "?local")); a.flush();
        check(a.playbackControls.loads == 1);
        a.playbackControls.localDanmuSelected = false;
        a.manual = true;
        fire(child(two, SECOND + "?manual")); a.flush();
        check(a.playbackControls.loads == 1);
        a.manual = false;
        a.automatic = true; a.playbackControls.danmuSegmentCache = new Object();
        fire(child(two, SECOND + "?auto")); a.flush();
        check(a.playbackControls.loads == 1);
        a.automatic = false;
        Cms.Episode parsed = new Cms.Episode();
        MobilePluginDanmaku.transfer(a, first, parsed); // unrelated parser
        a.playbackControls = new PlaybackControls(a, parsed);
        fire(child(two, SECOND)); a.flush();
        check(url(parsed).isEmpty());
        MobilePluginDanmaku.transfer(a, second, parsed);
        fire(child(two, SECOND)); a.flush();
        check(url(parsed).equals(SECOND) && a.playbackControls.loads == 1);
        MobilePluginDanmaku retry = new MobilePluginDanmaku(a, 0);
        retry.resolve((flag,id) -> { RefreshEvent.danmaku(FIRST); return "{}"; }, "", "retry");
        a.flush();
        retry.bind(a.activeEpisode, parsed);
        check(url(parsed).equals(SECOND)); // explicit result wins over a waiting push
        fire(child(two, FIRST)); a.flush(); // superseded attempt on the same raw/result pair
        check(url(parsed).equals(SECOND));
        try {
            retry.resolve((flag,id) -> { throw new java.io.IOException(); }, "", "");
            throw new AssertionError();
        } catch (java.io.IOException expected) {}
        RefreshEvent.danmaku(FIRST); a.flush();
        check(url(parsed).equals(SECOND));
        fire(child(retry, FIRST)); MainActivity.activeActivity = new MainActivity(); a.flush();
        check(url(parsed).equals(SECOND));
        MainActivity.activeActivity = a;
        fire(child(retry, FIRST)); a.destroyed = true; a.flush(); a.destroyed = false;
        check(url(parsed).equals(SECOND));
        RefreshEvent.danmaku(SECOND); a.flush(); // existing direct URL can still refresh
        check(a.playbackControls.loads == 2 && url(parsed).equals(SECOND));
        fire(child(retry, SECOND + "?return"));
        a.playbackControls = null;
        a.inlinePlayer = new MobileInlinePlayer(a, parsed);
        a.flush();
        check(a.inlinePlayer.loads == 1 && url(parsed).endsWith("?return"));
        a.inlinePlayer.closed = true;
        fire(child(retry, FIRST)); a.flush();
        check(a.inlinePlayer.loads == 1 && url(parsed).endsWith("?return"));
        a.inlinePlayer.closed = false;
        Cms.Episode original = a.activeEpisode;
        fire(child(retry, FIRST)); a.activeEpisode = new Cms.Episode(); a.flush();
        check(a.inlinePlayer.loads == 1 && url(parsed).endsWith("?return"));
        a.activeEpisode = original;
        fire(child(retry, FIRST)); CloudTvSession.current.epoch++; a.flush();
        check(url(parsed).endsWith("?return"));
        a.activeEpisode = new Cms.Episode();
        Cms.Episode third = new Cms.Episode();
        MobilePluginDanmaku lost = new MobilePluginDanmaku(a, 1);
        MobilePluginDanmaku chosen = new MobilePluginDanmaku(a, 1);
        fire(child(lost, FIRST));
        chosen.bind(a.activeEpisode, third);
        a.inlinePlayer = new MobileInlinePlayer(a, third);
        a.flush();
        check(url(third).isEmpty() && a.inlinePlayer.loads == 0);
        fire(child(chosen, SECOND)); a.flush();
        check(url(third).equals(SECOND) && a.inlinePlayer.loads == 1);
        System.out.println("PASS mobile plugin push ownership, " + checks + " checks");
    }
"""


def between(source, start, stop):
    pos = source.index(start)
    return source[pos:source.index(stop, pos)]


def run(base=None):
    def read(name):
        path = SRC / (name + ".java")
        if not base:
            return path.read_text("utf8")
        ref = base + ":" + path.relative_to(ROOT.parent).as_posix()
        return subprocess.check_output(["git", "show", ref], cwd=ROOT).decode("utf8")

    engine, full, inline = map(read, ["CspEngine", "PlaybackControls", "MobileInlinePlayer"])
    fields = ""
    if base:
        fields = between(engine, "    static volatile String pendingPluginDanmaku",
                         "    static volatile PluginApplication pluginAppWrapper")
    else:
        controller = read("PlaybackController")
        for source in (controller, engine, full, inline):
            assert "consumeRecentPluginDanmaku" not in source and "pendingPluginDanmaku" not in source
        assert controller.count("selectedPushes.bind(finalEp, resolved)") == 2
        assert "pushes = alternative;" in controller
    callback = between(engine, "    public static void onPluginDanmaku", "    final Application app;")
    bridge = """package com.cloud.movie;
public class CspEngine {
    public static void onPluginUiRefresh() {}
    public static void onPluginConfigRefresh() {}
""" + fields + callback + "}\n"
    probe = (HOST.replace("/* OWNER */", "" if base else "volatile MobilePluginDanmaku pluginDanmaku;")
             .replace("/* CHECKS */", OLD if base else CURRENT)
             .replace("/* EXTRACT */", between(read("MediaOptions"), "    static String extractDanmakuUrl(",
                                                "    static boolean looksLikePlayableUrl("))
             .replace("/* FULL */", between(full, "    void applyExternalDanmaku(",
                                            "    static String resolveSubscriptionDanmakuUrl("))
             .replace("/* INLINE */", between(inline, "    void attachPluginDanmaku(" if base else
                                              "    boolean ownsPluginDanmaku(", "    void showAccountWaiting(")))
    json_jar = ensure_json_jar()
    with tempfile.TemporaryDirectory(prefix="push-") as temp:
        work = Path(temp)
        (work / "PushCheck.java").write_text(probe, "utf8")
        (work / "CspEngine.java").write_text(bridge, "utf8")
        sources = [work / "PushCheck.java", work / "CspEngine.java", SRC / "ProxyAddress.java",
                   ROOT / "src/main/java/com/fongmi/android/tv/event/RefreshEvent.java"]
        if not base:
            sources.append(SRC / "MobilePluginDanmaku.java")
        subprocess.run([BIN / "javac", "-encoding", "UTF-8", "--release", "8", "-cp", json_jar, "-d", work,
                        *sources], check=True, cwd=work, timeout=60)
        subprocess.run([BIN / "java", "-cp", str(work) + os.pathsep + str(json_jar), "com.cloud.movie.PushCheck"],
                       check=True, cwd=work, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--compare-base", action="store_true")
    (ROOT / "build").mkdir(exist_ok=True)
    if parser.parse_args().compare_base:
        run("fef70303")
    run()
