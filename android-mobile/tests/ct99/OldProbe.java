import com.github.tvbox.osc.omni.OmniApi;
import com.github.tvbox.osc.omni.core.danmaku.DanmakuGeometry;
import com.github.tvbox.osc.omni.core.media.DanmakuCache;
import com.github.tvbox.osc.omni.core.media.DanmakuQuery;
import com.github.tvbox.osc.omni.core.media.LocalDanmakuReference;
import java.nio.file.*;
import java.util.*;
import org.json.*;

// Only the JS provider is replaced, below the reference and gzip cache checks.
class LocalDanmakuRuntime {
    static final LocalDanmakuRuntime INSTANCE = new LocalDanmakuRuntime();
    static LocalDanmakuRuntime get() { return INSTANCE; }
    String namespace() { return "fixture"; }
    JSONArray wire;
    int reads;
    JSONObject call(String method, JSONObject args, long timeout, Object token) {
        if (!method.equals("comments") || args.getInt("episodeId") != 4) throw new AssertionError(method);
        reads++;
        return new JSONObject().put("success", true).put("comments", wire);
    }
}

public class OldProbe {
    // Record writes made by Parser. No DFM ordering, scheduling, placement or pixels.
    static class Recorder {
        static class BaseDanmaku {
            static final int TYPE_SCROLL_RL = 1, TYPE_FIX_TOP = 5, TYPE_FIX_BOTTOM = 4;
            int index, textColor, textShadowColor, type;
            Object flags;
            String text;
            long ms;
            float textSize;
            void setTimer(Object timer) {}
            void setTime(long t) { ms = t; }
        }
        static class Danmakus extends ArrayList<BaseDanmaku> {
            Danmakus(int sort) {}
            Object obtainSynchronizer() { return this; }
            void addItem(BaseDanmaku item) { add(item); }
        }
        static class IDanmakus { static final int ST_BY_TIME = 0; }
        static class Color { static final int BLACK = 0xff000000, WHITE = 0xffffffff; }
        static class DanmakuUtils { static void fillText(BaseDanmaku d, String text) { d.text = text; } }
        Recorder mContext = this, mDanmakuFactory = this;
        Object mGlobalFlagValues, mTimer;
        int index;
        float mDispDensity = 1.5f;
        List<OmniApi.DanmakuComment> sourceItems;
        BaseDanmaku createDanmaku(int type, Recorder context) {
            BaseDanmaku d = new BaseDanmaku();
            d.type = type;
            return d;
        }
    }

    // Host inputs and a prepared DFM seek recorder for the actual MyVideoView clock methods.
    static class ClockInputs {
        long position;
        long getCurrentPosition() { return position; }
        void seekTo(long target) { position = target; }
        static class Looper {
            static int myLooper() { return 1; }
            static int getMainLooper() { return 1; }
        }
        static class SystemClock {
            static long now;
            static long uptimeMillis() { return now; }
        }
        static class DanmakuTimer { long currMillisecond; }
        static class Sink {
            long target;
            boolean isPrepared() { return true; }
            void seekTo(long ms) { target = ms; }
        }
        Sink danmuView = new Sink();
    }

    static JSONArray seek(JSONObject s) {
        ClockProbe clock = new ClockProbe();
        ClockInputs.DanmakuTimer timer = new ClockInputs.DanmakuTimer();
        ClockInputs.SystemClock.now = 10000;
        for (Object t : s.getJSONArray("pts")) {
            int ms = (int) t;
            if (ms >= 30000) break;
            clock.position = ms;
            if (ms % 1000 == 0) clock.getCurrentPosition();
            timer.currMillisecond = ms;
            clock.updateTimer(timer);
            check(timer.currMillisecond == ms);
            ClockInputs.SystemClock.now += 20;
        }
        JSONArray targets = new JSONArray();
        for (Object t : s.getJSONArray("seeks")) {
            clock.seekTo((int) t);
            timer.currMillisecond = clock.danmuView.target;
            clock.updateTimer(timer);
            check(timer.currMillisecond == (int) t);
            targets.put(timer.currMillisecond);
            clock.getCurrentPosition();
            ClockInputs.SystemClock.now += 20;
        }
        return targets;
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static void replay(JSONObject s, String profile, int w, int h) throws Exception {
        JSONArray rows = s.getJSONArray(profile), wire = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i);
            int mode = r.getInt("mode");
            wire.put(new JSONObject().put("text", r.getString("text")).put("time", r.getInt("ms") / 1000d)
                    .put("mode", mode == 5 ? 1 : mode == 4 ? 2 : 0)
                    .put("color", String.format(Locale.ROOT, "#%06X", r.getInt("color"))));
        }
        Speed.requested = s.getInt("travel") / 1000f;
        check(Speed.danmakuSpeedSeconds() == Speed.requested);
        int ceiling = DanmakuGeometry.areaHeightPx(h, s.getInt("area"));
        LocalDanmakuRuntime runtime = LocalDanmakuRuntime.get();
        runtime.wire = wire;
        String key = LocalDanmakuReference.create(DanmakuQuery.seasonEpisode("第4集")[1], runtime.namespace(), "");
        DanmakuCache.install(Files.createDirectory(Paths.get("cache-" + profile + "-" + w)).toFile());
        for (String pass : new String[]{"cold", "hot"}) {
            Direct parser = new Direct();
            int before = runtime.reads;
            parser.sourceItems = Local.comments(key, null);
            int reads = runtime.reads - before;
            check(reads == (pass.equals("cold") ? 1 : 0));
            check(DanmakuCache.get(LocalDanmakuReference.create(2, runtime.namespace(), "")) == null);
            Recorder.Danmakus parsed = parser.parse();
            check(parsed.size() == Math.min(rows.length(), 20000));
            int first30 = 0;
            long drift = 0;
            for (Recorder.BaseDanmaku d : parsed) {
                JSONObject r = rows.getJSONObject(d.index);
                check(d.text.equals(r.getString("text")) && d.type == r.getInt("mode")
                        && (d.textColor & 0xffffff) == r.getInt("color")
                        && d.textSize * DanmakuGeometry.textScaleFactor(100) == s.getInt("font"));
                drift = Math.max(drift, Math.abs(d.ms - r.getLong("ms")));
                if (d.ms < 30000) first30++;
            }
            check(drift <= 1);
            System.out.println(new JSONObject().put("profile", profile).put("width", w).put("pass", pass)
                    .put("reads", reads).put("heightLimit", ceiling).put("factor", Speed.danmakuScrollSpeedFactor())
                    .put("parsed", parsed.size()).put("parsed30", first30).put("drift", drift)
                    .put("seeks", seek(s)).put("first", parsed.get(0).ms).put("last", parsed.get(first30 - 1).ms));
        }
    }

    public static void main(String[] args) throws Exception {
        JSONObject s = new JSONObject(new String(Files.readAllBytes(Paths.get(args[0])), "UTF-8"));
        for (String profile : new String[]{"regular", "burst", "dense"}) {
            for (Object view : s.getJSONArray("views")) {
                JSONArray v = (JSONArray) view;
                replay(s, profile, v.getInt(0), v.getInt(1));
            }
        }
    }
}
