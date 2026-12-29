"""Exercise the production inline layer with deterministic callbacks, without an Android device."""

from pathlib import Path
import subprocess
import tempfile

from run_danmu_checks import tool


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/main/java/com/cloud/movie/MobileInlineDanmu.java"

# The UI, preference and request doubles below control delivery order. The lifecycle,
# episode checks, button description and feedback decisions all run from the app source.
HARNESS = r"""
package com.cloud.movie;
import java.util.*;
import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

class MobileInlinePlayer {}
class Cms {
    static class Video { String title = "sample"; }
    static class Episode { String name = "one", url = ""; Object headers; }
    static class Site {}
    static class Line {}
}
class CloudTvSession {
    long gen;
    long generation() { return gen; }
    static CloudTvSession get(MainActivity a) { return a.session; }
}
class MobileIcons {
    static int IC_PLAYER_DANMU;
    static class IconView { void setStrokeWidthUnits(float n) {} void setTint(int n) {} }
    static IconView create(Object a,int kind,float size,int tint) { return new IconView(); }
}
class MobileMotion { static void bindPress(Object view,float scale) {} }
class Gravity { static int CENTER; }
class FrameLayout {
    boolean selected;
    String description;
    FrameLayout(Object o) {}
    static class LayoutParams { LayoutParams(int... args) {} }
    void setPadding(int... args) {}
    void setTag(String s) {}
    void addView(Object v,Object p) {}
    void removeView(Object v) {}
    void setOnClickListener(Consumer<Object> c) {}
    void setSelected(boolean v) { selected = v; }
    boolean isSelected() { return selected; }
    void setContentDescription(String s) { description = s; }
    void setBackground(Object v) {}
}
class MoviePlayer {
    int getCurrentPosition() { return 1234; }
    boolean isPlaying() { return true; }
    float getSpeed() { return 1; }
    int getDuration() { return 60000; }
}
class DanmuViewport {}
class DanmakuView {
    DanmuViewport viewport;
    boolean closed, enabled;
    long timeOffsetMs;
    interface Clock { int position(); boolean playing(); }
    interface Listener { void loaded(int count); void error(String message); }
    DanmakuView(MainActivity a,Clock clock) {}
    void setTag(String s) {}
    void setPipMode(boolean on) {}
    void onSeekInitiated() {}
    void onSeekSettled(long p) {}
    void setPlaySpeed(float s) {}
    void applyConfig(DanmuConfig c) {}
    void attachSegmentCache(DanmuSegmentCache c) {}
    boolean playingWindow(DanmuSegmentCache c, int index) { return true; }
    void switchedTrack() {}
    void enabled(boolean b) { enabled = b; }
    void close() { closed = true; }
    static Object sanitizeDanmakuHeaders(String u,String s,Object h) { return h; }
    static int direct = -1;
    int directWindowCount(int pos) { return direct; }
    void load(String u,Object h,Listener l) { l.loaded(2000); }
}
class DanmuSegmentCache {
    static int binds;
    DanmuSegmentCache(DanmuProvider p) {}
    void bindSession(String ref) { binds++; }
    void onPlaybackTick(int pos,boolean playing) {}
    void close() {}
}
class DanmuProvider { static class MatchQuery { MatchQuery(Object... args) {} } }
class Candidate { String boundEpisodeId = "episode"; }
class CancellationToken {
    boolean stopped;
    boolean isCancelled() { return stopped; }
    void cancel() { stopped = true; }
}
class DandanplayProvider extends DanmuProvider {
    List<Candidate> matchOrSearch(MatchQuery q,CancellationToken t) throws IOException {
        throw new IOException("internal service response");
    }
}
class SeasonParser {
    static class SeasonMeta { String baseTitle = ""; int seasonNumber = 1; }
    static SeasonMeta parseSeasonMeta(String s) { return new SeasonMeta(); }
}
class EpisodeNameCleaner {
    int episodeNumber = 1;
    static String cleanSearchTitle(String s) { return s; }
    static EpisodeNameCleaner clean(String s,String t,int n) { return new EpisodeNameCleaner(); }
}
class DanmuConfig {
    boolean enabled;
    boolean visible = true;
    final List<String> serverUrls = new ArrayList<>();
    DandanplayProvider createProvider() { return new DandanplayProvider(); }
}
class DanmuSettingsPanel {
    static String PREFS_FILE = "test", KEY_ENABLED = "on";
    static String KEY_SHOW_SCROLL = "roll", KEY_SHOW_TOP = "top", KEY_SHOW_BOTTOM = "bottom",
            KEY_BLOCK_RULES = "rules", KEY_TIME_OFFSET_MS = "offset";
    static DanmuConfig loadConfig(MainActivity a,boolean tv) { return a.cfg; }
}
class PlaybackControls {
    static DanmuConfig withSubscriptionDanmuServers(MainActivity a,Cms.Site s,DanmuConfig c) { return c; }
    static boolean shouldApplyAsyncMatchResult(DanmuConfig old,DanmuConfig now) { return now.enabled; }
    static List<String> collectResolvedDanmakuUrls(Object... args) {
        return DanmakuView.direct < 0 ? Collections.emptyList() : Collections.singletonList("direct");
    }
}
class MobileDanmuPlayback {
    static final int DENSE_WINDOW = 30;
    static boolean visible(DanmuConfig cfg) { return cfg.enabled && cfg.visible; }
}
class Requests {
    int comments;
    int attachments, position, hides;
    void hide(Object... args) { hides++; }
    int watches;
    void watch(DanmuSegmentCache c, Candidate best, Cms.Site site, Cms.Video video, Cms.Episode raw,
            java.util.function.IntPredicate check, java.util.function.Consumer<Candidate> selected) {
        check.test(0);
        watches++;
    }
    boolean keepAutomatic(Object... args) { return comments >= MobileDanmuPlayback.DENSE_WINDOW; }
    boolean richerThanDirect(int position, long offset, int n) { return comments >= Math.max(4, 2*n); }
    interface Ready { void done(DanmuProvider p,Candidate c,boolean failed); }
    Ready reply;
    boolean disabled;
    boolean bound(Object... args) { return false; }
    void cancel(Object... args) {}
    CancellationToken attach(Cms.Site s,Cms.Video v,Cms.Line l,Cms.Episode e,int pos,DanmuConfig cfg,Ready done) {
        attachments++;
        position = pos;
        reply = done;
        return disabled ? null : new CancellationToken();
    }
}
class SharedPreferences {
    interface OnSharedPreferenceChangeListener { void onSharedPreferenceChanged(SharedPreferences prefs, String key); }
    OnSharedPreferenceChangeListener listener;
    void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { listener = l; }
    void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { if (listener == l) listener = null; }
    MainActivity edit() { return (MainActivity) this; }
}
class MainActivity extends SharedPreferences {
    static int MODE_PRIVATE;
    boolean focused = true;
    final DanmuConfig cfg = new DanmuConfig();
    final CloudTvSession session = new CloudTvSession();
    final MobileInlinePlayer inlinePlayer = new MobileInlinePlayer();
    final Requests mobileDanmu = new Requests();
    final List<String> messages = new ArrayList<>();
    final Executor worker = Runnable::run;
    final Ui ui = new Ui();
    static class Ui { void post(Runnable r) { r.run(); } }
    Cms.Episode activeEpisode = new Cms.Episode();
    int dp(int x) { return x; }
    Object bg(int x,int y) { return null; }
    void toast(String msg) { messages.add(msg); }
    boolean hasWindowFocus() { return focused; }
    boolean isFinishing() { return false; }
    boolean isDestroyed() { return false; }
    MainActivity getSharedPreferences(String file,int mode) { return this; }
    MainActivity edit() { return this; }
    MainActivity putBoolean(String key,boolean v) { cfg.enabled = v; return this; }
    void apply() {}
}

public final class InlineFeedbackChecks {
    final MainActivity a = new MainActivity();
    final MobileInlineDanmu layer = new MobileInlineDanmu(a, a.inlinePlayer, () -> {});
    final Cms.Site site = new Cms.Site();
    final Cms.Video video = new Cms.Video();

    static void check(boolean value) { if (!value) throw new AssertionError(); }
    void attach(boolean manual) {
        if (manual) check(layer.togglePreference(a.activeEpisode));
        else a.cfg.enabled = true;
        layer.attach(new MoviePlayer(), site, video, new Cms.Line(), a.activeEpisode, null, 0);
    }
    public static void main(String[] args) {
        InlineFeedbackChecks hidden = new InlineFeedbackChecks();
        hidden.a.cfg.visible = false;
        hidden.attach(true);
        check(hidden.a.mobileDanmu.reply == null && hidden.layer.toggle.isSelected());
        hidden.a.cfg.visible = true;
        hidden.a.listener.onSharedPreferenceChanged(hidden.a, "roll");
        hidden.a.listener.onSharedPreferenceChanged(hidden.a, "top");
        check(hidden.a.mobileDanmu.attachments == 1 && hidden.a.mobileDanmu.position == 1234);
        hidden.a.mobileDanmu.reply.done(new DanmuProvider(), new Candidate(), false);
        hidden.a.cfg.visible = false;
        hidden.a.listener.onSharedPreferenceChanged(hidden.a, "top");
        hidden.a.cfg.visible = true;
        hidden.a.listener.onSharedPreferenceChanged(hidden.a, "bottom");
        check(hidden.a.mobileDanmu.attachments == 1 && hidden.a.mobileDanmu.hides == 1);
        hidden.layer.release();
        check(hidden.a.listener == null);
        for (boolean service : new boolean[]{false,true}) {
            InlineFeedbackChecks f = new InlineFeedbackChecks();
            f.attach(true);
            f.a.mobileDanmu.reply.done(null,null,service);
            String reason = service ? "暂不可用" : "未匹配";
            check(f.a.messages.size() == 2 && f.a.messages.get(1).contains(reason));
            check(f.layer.toggle.isSelected() && f.layer.toggle.description.contains(reason));
            f.attach(false);
            f.a.mobileDanmu.reply.done(null,null,service);
            check(f.a.messages.size() == 2);
        }
        for (int mode = 0; mode < 7; ++mode) {
            InlineFeedbackChecks f = new InlineFeedbackChecks();
            f.attach(true);
            Requests.Ready late = f.a.mobileDanmu.reply;
            switch (mode) {
                case 0: f.a.activeEpisode = new Cms.Episode(); break;
                case 1: f.a.session.gen++; break;
                case 2: f.layer.setPip(true); break;
                case 3: f.a.focused = false; break;
                case 4: f.layer.release(); break;
                case 5: f.attach(false); break;
                case 6: check(!f.layer.togglePreference(f.a.activeEpisode));
                    f.layer.cancel(f.site, f.video, f.a.activeEpisode); break;
            }
            int before = f.a.messages.size();
            late.done(null,null,true);
            check(f.a.messages.size() == before);
        }
        InlineFeedbackChecks ok = new InlineFeedbackChecks();
        ok.attach(true);
        ok.a.mobileDanmu.reply.done(new DanmuProvider(), new Candidate(), false);
        check(DanmuSegmentCache.binds == 2 && ok.a.messages.size() == 1 && ok.a.mobileDanmu.watches == 1);
        InlineFeedbackChecks off = new InlineFeedbackChecks();
        off.a.mobileDanmu.disabled = true;
        off.attach(true);
        check(off.a.messages.get(1).contains("当前片源"));
        InlineFeedbackChecks custom = new InlineFeedbackChecks();
        custom.a.cfg.serverUrls.add("test");
        custom.attach(true);
        check(custom.a.messages.get(1).equals("未取得本集弹幕，请检查自定义服务"));
        for (int count : new int[]{0, 6, 122}) {
            InlineFeedbackChecks f = new InlineFeedbackChecks();
            DanmakuView.direct = 5;
            f.a.mobileDanmu.comments = count;
            int before = DanmuSegmentCache.binds;
            f.attach(true);
            f.a.mobileDanmu.reply.done(new DanmuProvider(), count == 0 ? null : new Candidate(), count == 0);
            check(f.a.messages.size() == 1);
            check((DanmuSegmentCache.binds > before) == (count == 122));
            check(f.a.mobileDanmu.watches == 0);
            check(f.layer.playingAutomatic(f.site, f.video, f.a.activeEpisode) == (count == 122));
        }
        DanmakuView.direct = 40;
        InlineFeedbackChecks dense = new InlineFeedbackChecks();
        dense.attach(true);
        check(dense.a.mobileDanmu.reply == null);
        DanmakuView.direct = 2;
        InlineFeedbackChecks customDirect = new InlineFeedbackChecks();
        customDirect.a.cfg.serverUrls.add("user");
        customDirect.attach(true);
        check(customDirect.a.mobileDanmu.reply == null);
        System.out.println("PASS inline danmu feedback, silent autoplay, cancellation and account guards");
    }
}
"""


def main():
    # Replace Android imports and the three nested aliases with the harness types.
    body = SOURCE.read_text(encoding="utf8").split("final class MobileInlineDanmu {", 1)[1]
    with tempfile.TemporaryDirectory(prefix="inline-feedback-") as temp:
        src = Path(temp) / "InlineFeedbackChecks.java"
        src.write_text(HARNESS + "\nfinal class MobileInlineDanmu {" + body, encoding="utf8")
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "-d", temp, str(src)], check=True)
        subprocess.run([tool("java"), "-cp", temp, "com.cloud.movie.InlineFeedbackChecks"], check=True)


if __name__ == "__main__":
    main()
