import java.net.URI;
import java.nio.file.*;
import java.util.*;
import javax.tools.*;

/** JDK 17 launcher. Compile read-only Old files and selected methods without exporting source. */
public class CompileOld {
    private static JavaFileObject unit(String name, String text) {
        return new SimpleJavaFileObject(URI.create("mem:///" + name + ".java"), JavaFileObject.Kind.SOURCE) {
            public CharSequence getCharContent(boolean ignoreErrors) { return text; }
        };
    }

    private static String between(String text, String start, String end) {
        int i = text.indexOf(start);
        int j = text.indexOf(end, i + 1);
        if (i < 0 || j < i || text.lastIndexOf(start) != i)
            throw new IllegalStateException("Review Old source boundary: " + start);
        return text.substring(i, j);
    }

    public static void main(String[] args) throws Exception {
        Path osc = Path.of(args[0]), core = osc.resolve("omni/core");
        String api = Files.readString(osc.resolve("omni/OmniApi.java"));
        String prefs = Files.readString(core.resolve("prefs/PlayerPrefs.java"));
        String parser = Files.readString(osc.resolve("player/danmu/Parser.java"));
        String view = Files.readString(osc.resolve("player/MyVideoView.java"));
        String local = Files.readString(osc.resolve("omni/danmaku/LocalDanmaku.java"));
        List<JavaFileObject> files = new ArrayList<>();
        files.add(unit("OmniApi", """
            package com.github.tvbox.osc.omni;
            import java.util.*;
            import org.json.*;
            import android.text.TextUtils;
            public class OmniApi {
            """ + between(api, "public static class DanmakuComment {", "\n    }") + "}\n"
                + between(api, "static List<DanmakuComment> parseComments(JSONArray items) {",
                         "public static String danmakuCommentsToJson") + "}"));
        files.add(unit("Speed", """
            class Speed {
                static float requested;
                static class HawkUtils { static float getDanmuSpeed() { return requested; } }
            """ + between(prefs, "private static final float[] DANMAKU_DURATIONS", "public static final String[] DANMAKU_SPEED_LABELS")
                + between(prefs, "public static int danmakuSpeedIndex()", "public static void setDanmakuSpeedIndex")
                + between(prefs, "public static float danmakuSpeedSeconds()", "public static int danmakuMaxLine()")
                + between(prefs, "private static int clamp(int value", "\n    }") + "}}"));
        // Stop at the DFM boundary. The XML fallback and all network paths are excluded.
        files.add(unit("Direct", """
            import com.github.tvbox.osc.omni.core.danmaku.DanmakuGeometry;
            import android.text.TextUtils;
            class Direct extends OldProbe.Recorder {
            """ + between(parser, "protected Danmakus parse()", "for (Danmu.Data data")
                + "throw new AssertionError(); }\n"
                + between(parser, "private int toDanmakuType", "private boolean isPercentageNumber") + "}"));
        files.add(unit("Local", """
            import com.github.tvbox.osc.omni.OmniApi;
            import com.github.tvbox.osc.omni.core.media.*;
            import com.github.tvbox.osc.omni.danmaku.local.Cancellation;
            import android.text.TextUtils;
            import java.util.*;
            import org.json.*;
            class Local {
                static class Log { static void d(String tag, String message) {} }
            """ + between(local, "public static List<OmniApi.DanmakuComment> comments(String reference, Cancellation token)",
                          "private static Cancellation cancellation(") + "}"));
        files.add(unit("ClockProbe", """
            class ClockProbe extends OldProbe.ClockInputs {
            """ + between(view, "private volatile float playSpeed", "public MyVideoView(")
                + between(view, "public long getCurrentPosition()", "public int[] getVideoSize()")
                + between(view, "public void seekTo(long pos)", "\n    }") + "}"
                + between(view, "private boolean haveDanmu()", "public void setDanmuView")
                + between(view, "public void updateTimer(DanmakuTimer timer)", "\n    }") + "}}"));
        files.add(unit("TextUtils", """
            package android.text;
            public class TextUtils { public static boolean isEmpty(CharSequence x) { return x == null || x.length() == 0; } }
            """));
        files.add(unit("Hawk", """
            package com.orhanobut.hawk;
            public class Hawk {
                public static boolean contains(String k) { return false; }
                public static String get(String k, String fallback) { throw new AssertionError(); }
                public static void delete(String k) { throw new AssertionError(); }
            }
            """));
        files.add(unit("ErrnoException", "package android.system; public class ErrnoException extends Exception {}"));
        files.add(unit("Os", """
            package android.system;
            import java.nio.file.*;
            public class Os {
                public static void rename(String a, String b) throws ErrnoException {
                    try { Files.move(Paths.get(a), Paths.get(b), StandardCopyOption.ATOMIC_MOVE); }
                    catch (java.io.IOException e) { throw new ErrnoException(); }
                }
            }
            """));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        try (var fm = javac.getStandardFileManager(null, null, java.nio.charset.StandardCharsets.UTF_8)) {
            fm.getJavaFileObjectsFromPaths(List.of(Path.of(args[1]), core.resolve("danmaku/DanmakuGeometry.java"),
                    core.resolve("media/DanmakuQuery.java"), core.resolve("media/DanmakuCache.java"),
                    core.resolve("media/LocalDanmakuReference.java"), osc.resolve("omni/danmaku/local/Cancellation.java"),
                    core.resolve("media/cache/DanmakuCacheFilePolicy.java"))).forEach(files::add);
            if (!javac.getTask(null, fm, null, List.of("-proc:none", "--release", "8", "-d", "."),
                    null, files).call()) throw new IllegalStateException("Old compile failed");
        }
    }
}
