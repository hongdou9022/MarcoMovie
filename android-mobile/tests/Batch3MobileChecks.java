package com.cloud.movie;

import android.content.Context;
import android.content.SharedPreferences;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/**
 * End-to-end deterministic regression checks for Batch 3 (P1-P5):
 * - P1: Unified engine selection/fallback, inline background/lock-screen/Home audio lifecycle
 * - P2: HLS separated audio track offline bundle + embedded audio + multi-lang + failure + resume
 * - P3: IntroDB v4 intro[]/credits[] ms semantics, 45m/43m/2m, cold open, stale episode, last ep
 * - P4: MDBList private-prefs wording, functional token request, zero token leakage in logs
 * - P5: Low-space update resume (100/80/50/30 MiB), HTTP 200/bad-206/416, complete/digest/signer
 */
public final class Batch3MobileChecks {
    private static int checks;

    private static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        checks++;
        System.out.println("PASS " + name);
    }

    static final class MapPrefs implements SharedPreferences {
        private final Map<String, Object> data = new HashMap<>();

        @Override
        public synchronized Map<String, ?> getAll() {
            return new HashMap<>(data);
        }

        @Override
        public synchronized String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        @SuppressWarnings("unchecked")
        public synchronized Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = data.get(key);
            return v instanceof Set ? new HashSet<>((Set<String>) v) : defValues;
        }

        @Override
        public synchronized int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }

        @Override
        public synchronized long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }

        @Override
        public synchronized float getFloat(String key, float defValue) {
            Object v = data.get(key);
            return v instanceof Float ? (Float) v : defValue;
        }

        @Override
        public synchronized boolean getBoolean(String key, boolean defValue) {
            Object v = data.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }

        @Override
        public synchronized boolean contains(String key) {
            return data.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> puts = new HashMap<>();
                private final Set<String> removes = new HashSet<>();
                private boolean clear;

                @Override
                public Editor putString(String k, String v) {
                    puts.put(k, v);
                    removes.remove(k);
                    return this;
                }

                @Override
                public Editor putStringSet(String k, Set<String> v) {
                    puts.put(k, v);
                    removes.remove(k);
                    return this;
                }

                @Override
                public Editor putInt(String k, int v) {
                    puts.put(k, v);
                    removes.remove(k);
                    return this;
                }

                @Override
                public Editor putLong(String k, long v) {
                    puts.put(k, v);
                    removes.remove(k);
                    return this;
                }

                @Override
                public Editor putFloat(String k, float v) {
                    puts.put(k, v);
                    removes.remove(k);
                    return this;
                }

                @Override
                public Editor putBoolean(String k, boolean v) {
                    puts.put(k, v);
                    removes.remove(k);
                    return this;
                }

                @Override
                public Editor remove(String k) {
                    removes.add(k);
                    puts.remove(k);
                    return this;
                }

                @Override
                public Editor clear() {
                    clear = true;
                    puts.clear();
                    removes.clear();
                    return this;
                }

                @Override
                public boolean commit() {
                    apply();
                    return true;
                }

                @Override
                public void apply() {
                    synchronized (MapPrefs.this) {
                        if (clear) data.clear();
                        for (String r : removes) data.remove(r);
                        for (Map.Entry<String, Object> e : puts.entrySet()) {
                            if (e.getValue() == null) data.remove(e.getKey());
                            else data.put(e.getKey(), e.getValue());
                        }
                    }
                }
            };
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}

        @Override
        public void unregisterOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener l) {}
    }

    // -------------------------------------------------------------------------
    // P1: Unified engine selection, fallback ladder & background audio lifecycle
    // -------------------------------------------------------------------------
    private static void testP1EngineAndLifecycle(File srcRoot) throws Exception {
        PlaybackController.EnginePlan m3 = PlaybackController.planEngine(0, new JSONObject(), true);
        PlaybackController.EnginePlan sys =
                PlaybackController.planEngine(1, new JSONObject(), true);
        PlaybackController.EnginePlan ijk =
                PlaybackController.planEngine(2, new JSONObject(), true);
        PlaybackController.EnginePlan mpv =
                PlaybackController.planEngine(3, new JSONObject(), true);
        check(
                m3.engine == PlaybackController.ENGINE_MEDIA3
                        && sys.engine == PlaybackController.ENGINE_SYSTEM
                        && ijk.engine == PlaybackController.ENGINE_IJK
                        && mpv.engine == PlaybackController.ENGINE_MPV
                        && mpv.fallbackReason.isEmpty(),
                "P1: planEngine maps 0=Media3, 1=System, 2=IJK, 3=MPV accurately");

        PlaybackController.EnginePlan mpvNoLib =
                PlaybackController.planEngine(3, new JSONObject(), false);
        check(
                mpvNoLib.engine == PlaybackController.ENGINE_MEDIA3
                        && mpvNoLib.fallbackReason.contains("MPV"),
                "P1: unavailable MPV falls back cleanly to Media3 with explicit reason");

        JSONObject drmMedia = new JSONObject().put("drmScheme", "widevine");
        PlaybackController.EnginePlan mpvDrm = PlaybackController.planEngine(3, drmMedia, true);
        check(
                mpvDrm.engine == PlaybackController.ENGINE_MEDIA3
                        && mpvDrm.fallbackReason.contains("DRM"),
                "P1: DRM stream forces Media3 with explicit fallback reason");

        // Fallback ladder: MPV -> Media3 -> Media3 SW -> System -> null
        JSONObject ladderMedia = new JSONObject();
        String step1 =
                PlaybackController.advanceFallbackPlan(
                        ladderMedia, PlaybackController.ENGINE_MPV, false, true);
        PlaybackController.EnginePlan p1 = PlaybackController.planEngine(3, ladderMedia, true);
        String step2 =
                PlaybackController.advanceFallbackPlan(
                        ladderMedia, p1.engine, p1.softwareFallback, true);
        PlaybackController.EnginePlan p2 = PlaybackController.planEngine(3, ladderMedia, true);
        String step3 =
                PlaybackController.advanceFallbackPlan(
                        ladderMedia, p2.engine, p2.softwareFallback, true);
        PlaybackController.EnginePlan p3 = PlaybackController.planEngine(3, ladderMedia, true);
        String step4 =
                PlaybackController.advanceFallbackPlan(
                        ladderMedia, p3.engine, p3.softwareFallback, true);
        check(
                step1 != null
                        && p1.engine == PlaybackController.ENGINE_MEDIA3
                        && !p1.softwareFallback
                        && step2 != null
                        && p2.engine == PlaybackController.ENGINE_MEDIA3
                        && p2.softwareFallback
                        && step3 != null
                        && p3.engine == PlaybackController.ENGINE_SYSTEM
                        && step4 == null,
                "P1: unified fallback ladder steps MPV -> Media3 -> Media3 SW -> System -> stop");
        check(
                PlaybackController.advanceFallbackPlan(
                                new JSONObject(), PlaybackController.ENGINE_MPV, false, false)
                        == null,
                "P1: autoSwitchKernel=false disables automatic kernel fallback");

        JSONObject sixStepMedia = new JSONObject();
        String proxyStep =
                PlaybackController.advanceFallbackPlan(
                        sixStepMedia, PlaybackController.ENGINE_MEDIA3, false, true, true, true);
        PlaybackController.EnginePlan afterProxy =
                PlaybackController.planEngine(0, sixStepMedia, true);
        String swStep =
                PlaybackController.advanceFallbackPlan(
                        sixStepMedia,
                        afterProxy.engine,
                        afterProxy.softwareFallback,
                        true,
                        true,
                        false);
        PlaybackController.EnginePlan afterSw =
                PlaybackController.planEngine(0, sixStepMedia, true);
        String sysStep =
                PlaybackController.advanceFallbackPlan(
                        sixStepMedia, afterSw.engine, afterSw.softwareFallback, true, true, false);
        PlaybackController.EnginePlan afterSys =
                PlaybackController.planEngine(0, sixStepMedia, true);
        String mpvStep =
                PlaybackController.advanceFallbackPlan(
                        sixStepMedia,
                        afterSys.engine,
                        afterSys.softwareFallback,
                        true,
                        true,
                        false);
        PlaybackController.EnginePlan afterMpv =
                PlaybackController.planEngine(0, sixStepMedia, true);
        check(
                proxyStep != null
                        && sixStepMedia.optBoolean(PlaybackController.MEDIA_KEY_DIRECT_URL_FALLBACK)
                        && swStep != null
                        && sysStep != null
                        && afterSys.engine == PlaybackController.ENGINE_SYSTEM
                        && mpvStep != null
                        && afterMpv.engine == PlaybackController.ENGINE_MPV,
                "P1: 6-arg advanceFallbackPlan recovers via Direct URL -> SW -> System -> MPV");
        check(
                PlaybackController.wasLoopbackCacheOrHlsUrl("http://127.0.0.1:41234/kcache/abc")
                        && PlaybackController.wasLoopbackCacheOrHlsUrl(
                                "http://127.0.0.1:41234/hls?sid=1")
                        && !PlaybackController.wasLoopbackCacheOrHlsUrl(
                                "https://cdn.example/video.mp4"),
                "P1: wasLoopbackCacheOrHlsUrl detects loopback proxy routes only");
        PlaybackController.FullscreenFallbackAction toMpvAction =
                PlaybackController.decideFullscreenKernelFallback(
                        false,
                        1000,
                        0,
                        0,
                        new JSONObject()
                                .put("_softwareFallback", true)
                                .put("_systemFallback", true),
                        false,
                        2,
                        0,
                        0,
                        0,
                        true,
                        true);
        check(
                toMpvAction.action
                        == PlaybackController.FullscreenFallbackAction.ACTION_MEDIA3_TO_MPV,
                "P1: 12-arg decideFullscreenKernelFallback escalates to MPV after System fallback");
        check(
                PlaybackController.computeDanmakuTopInsetPx(1920, 1080, 72) == 0
                        && PlaybackController.computeDanmakuTopInsetPx(1080, 1920, 72) == 72
                        && PlaybackController.computeDanmakuTopInsetPx(1080, 1920, -5) == 0,
                "Danmaku top inset clears gesture gap in landscape and retains cutout only in portrait");

        // Background/lock-screen/PiP audio policy
        check(
                MobileInlinePlayer.shouldContinuePlaybackInBackground(true, false, false),
                "P1: foreground playback continues");
        check(
                !MobileInlinePlayer.shouldContinuePlaybackInBackground(false, false, false),
                "P1: background/lock-screen with BACKGROUND_PLAY=false pauses audio (zero leak)");
        check(
                MobileInlinePlayer.shouldContinuePlaybackInBackground(false, false, true),
                "P1: background with BACKGROUND_PLAY=true permits audio");
        check(
                MobileInlinePlayer.shouldContinuePlaybackInBackground(false, true, false),
                "P1: active PiP permits playback");

        // Static wiring checks for MobileSettingsScreen, MainActivity, MobileRootShell,
        // MobileInlinePlayer, PlaybackController
        String settings = readUtf8(new File(srcRoot, "MobileSettingsScreen.java"));
        check(
                settings.contains("new int[] {0, 1, 2, 3}"),
                "P1 wiring: MobileSettingsScreen maps MPV to engine value 3 (not 2)");

        String mainAct = readUtf8(new File(srcRoot, "MainActivity.java"));
        check(
                mainAct.contains("inlinePlayer.onActivityStop(keepBgPlay)")
                        && mainAct.contains("mobilePrefs().getBoolean(Prefs.AUTO_PIP, true)"),
                "P1 wiring: MainActivity.onStop controls inlinePlayer & enables AUTO_PIP default=true");

        String rootShell = readUtf8(new File(srcRoot, "MobileRootShell.java"));
        check(
                rootShell.contains("if (a.inlinePlayer != null) {")
                        && rootShell.contains("a.inlinePlayer.detach();"),
                "P1 wiring: MobileRootShell.resume detaches inlinePlayer when returning to cached Home");

        String inlineSrc =
                readUtf8(new File(srcRoot, "MobileInlinePlayer.java")).replaceAll("\\s+", " ");
        check(
                inlineSrc.contains("PlaybackController.planEngine(")
                        && inlineSrc.contains("PlaybackController.createPlayerWithPlan(")
                        && inlineSrc.contains("PlaybackController.preparePlayUrl(")
                        && inlineSrc.contains("PlaybackController.advanceFallbackPlan(")
                        && inlineSrc.contains("allowBackgroundAudio() && !pausedForBackground")
                        && inlineSrc.contains(
                                "clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)"),
                "P1 wiring: MobileInlinePlayer shares engine plan/fallback, guards onPrepared, clears keep-screen-on");
    }

    // -------------------------------------------------------------------------
    // P2: HLS separated audio track offline download (real ffmpeg TS fixtures!)
    // -------------------------------------------------------------------------
    private static void testP2HlsSeparatedAudio(File mediaDir, File workDir) throws Exception {
        byte[] vSeg0 = Files.readAllBytes(new File(mediaDir, "v0.ts").toPath());
        byte[] vSeg1 = Files.readAllBytes(new File(mediaDir, "v1.ts").toPath());
        byte[] aSeg0 = Files.readAllBytes(new File(mediaDir, "a0.ts").toPath());
        byte[] aSeg1 = Files.readAllBytes(new File(mediaDir, "a1.ts").toPath());
        byte[] mux0 = Files.readAllBytes(new File(mediaDir, "mux0.ts").toPath());
        byte[] mux1 = Files.readAllBytes(new File(mediaDir, "mux1.ts").toPath());

        // 1. Unit tests on selectBestVariant: separated multi-lang, embedded (no URI), missing
        // group
        String multiLangMaster =
                "#EXTM3U\n"
                        + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"English\",LANGUAGE=\"en\",AUTOSELECT=YES,URI=\"audio_en.m3u8\"\n"
                        + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"中文原声\",LANGUAGE=\"zh\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio_zh.m3u8\"\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=800000,AUDIO=\"aud\"\n"
                        + "low.m3u8\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO=\"aud\"\n"
                        + "high.m3u8\n";
        DownloadManager.VariantSelection sepSel =
                DownloadManager.selectBestVariant(
                        multiLangMaster, "https://cdn.example/hls/master.m3u8");
        check(
                sepSel != null
                        && "https://cdn.example/hls/high.m3u8".equals(sepSel.videoUri)
                        && sepSel.audio != null
                        && "https://cdn.example/hls/audio_zh.m3u8".equals(sepSel.audio.uri)
                        && "zh".equals(sepSel.audio.language),
                "P2: selectBestVariant picks highest video variant + DEFAULT=YES zh separated audio");

        String embeddedMaster =
                "#EXTM3U\n"
                        + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"emb\",NAME=\"Muxed\",DEFAULT=YES\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=1800000,AUDIO=\"emb\"\n"
                        + "muxed.m3u8\n";
        DownloadManager.VariantSelection embSel =
                DownloadManager.selectBestVariant(
                        embeddedMaster, "https://cdn.example/hls/emb.m3u8");
        check(
                embSel != null
                        && "https://cdn.example/hls/muxed.m3u8".equals(embSel.videoUri)
                        && embSel.audio == null,
                "P2: selectBestVariant treats #EXT-X-MEDIA without URI as embedded muxed audio");

        String missingGroupMaster =
                "#EXTM3U\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=1800000,AUDIO=\"ghost_group\"\n"
                        + "video.m3u8\n";
        boolean missingGroupRejected = false;
        try {
            DownloadManager.selectBestVariant(
                    missingGroupMaster, "https://cdn.example/hls/bad.m3u8");
        } catch (DownloadManager.DownloadException expected) {
            missingGroupRejected = expected.getMessage().contains("ghost_group");
        }
        check(
                missingGroupRejected,
                "P2: missing declared AUDIO group throws explicit DownloadException");

        // 2. End-to-end HTTP server exercising DownloadManager directly
        final Map<String, AtomicInteger> hitCounts = new ConcurrentHashMap<>();
        final AtomicInteger failAudioSeg1Once = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        final int port = server.getAddress().getPort();
        final String base = "http://127.0.0.1:" + port;

        server.createContext(
                "/",
                (HttpExchange ex) -> {
                    String path = ex.getRequestURI().getPath();
                    hitCounts.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
                    try {
                        if ("/sep/master.m3u8".equals(path)) {
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    multiLangMaster.getBytes(StandardCharsets.UTF_8));
                        } else if ("/sep/high.m3u8".equals(path)) {
                            String pl =
                                    "#EXTM3U\n#EXT-X-TARGETDURATION:3\n#EXTINF:2.0,\nv0.ts\n#EXTINF:2.0,\nv1.ts\n#EXT-X-ENDLIST\n";
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    pl.getBytes(StandardCharsets.UTF_8));
                        } else if ("/sep/audio_zh.m3u8".equals(path)) {
                            String pl =
                                    "#EXTM3U\n#EXT-X-TARGETDURATION:3\n#EXTINF:2.0,\na0.ts\n#EXTINF:2.0,\na1.ts\n#EXT-X-ENDLIST\n";
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    pl.getBytes(StandardCharsets.UTF_8));
                        } else if ("/sep/v0.ts".equals(path)) {
                            sendBytes(ex, 200, "video/mp2t", vSeg0);
                        } else if ("/sep/v1.ts".equals(path)) {
                            sendBytes(ex, 200, "video/mp2t", vSeg1);
                        } else if ("/sep/a0.ts".equals(path)) {
                            sendBytes(ex, 200, "video/mp2t", aSeg0);
                        } else if ("/sep/a1.ts".equals(path)) {
                            if (failAudioSeg1Once.get() > 0) {
                                failAudioSeg1Once.decrementAndGet();
                                sendBytes(
                                        ex,
                                        403,
                                        "text/plain",
                                        "expired".getBytes(StandardCharsets.UTF_8));
                            } else {
                                sendBytes(ex, 200, "video/mp2t", aSeg1);
                            }
                        } else if ("/emb/master.m3u8".equals(path)) {
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    embeddedMaster.getBytes(StandardCharsets.UTF_8));
                        } else if ("/emb/muxed.m3u8".equals(path)) {
                            String pl =
                                    "#EXTM3U\n#EXT-X-TARGETDURATION:3\n#EXTINF:2.0,\nmux0.ts\n#EXTINF:2.0,\nmux1.ts\n#EXT-X-ENDLIST\n";
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    pl.getBytes(StandardCharsets.UTF_8));
                        } else if ("/emb/mux0.ts".equals(path)) {
                            sendBytes(ex, 200, "video/mp2t", mux0);
                        } else if ("/emb/mux1.ts".equals(path)) {
                            sendBytes(ex, 200, "video/mp2t", mux1);
                        } else if ("/fail-audio/master.m3u8".equals(path)) {
                            String bad =
                                    "#EXTM3U\n"
                                            + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Broken\",DEFAULT=YES,URI=\"missing_audio.m3u8\"\n"
                                            + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"aud\"\n"
                                            + "/sep/high.m3u8\n";
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    bad.getBytes(StandardCharsets.UTF_8));
                        } else if ("/sample-aes/master.m3u8".equals(path)) {
                            String enc =
                                    "#EXTM3U\n"
                                            + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"DRM\",DEFAULT=YES,URI=\"audio_drm.m3u8\"\n"
                                            + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"aud\"\n"
                                            + "/sep/high.m3u8\n";
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    enc.getBytes(StandardCharsets.UTF_8));
                        } else if ("/sample-aes/audio_drm.m3u8".equals(path)) {
                            String pl =
                                    "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k.key\"\n#EXTINF:2.0,\n/sep/a0.ts\n#EXT-X-ENDLIST\n";
                            sendBytes(
                                    ex,
                                    200,
                                    "application/vnd.apple.mpegurl",
                                    pl.getBytes(StandardCharsets.UTF_8));
                        } else {
                            sendBytes(
                                    ex,
                                    404,
                                    "text/plain",
                                    "not found".getBytes(StandardCharsets.UTF_8));
                        }
                    } catch (Exception e) {
                        ex.close();
                    }
                });
        server.start();

        File dlRoot = new File(workDir, "downloads-test");
        dlRoot.mkdirs();
        // Pre-seed a legacy single-file offline record before creating DownloadManager
        File legacyFile = new File(dlRoot, "legacy_offline.ts");
        Files.write(legacyFile.toPath(), mux0);
        File storeJson = new File(dlRoot, "downloads.json");
        JSONObject legacyItem =
                new JSONObject()
                        .put("id", "legacy1")
                        .put("key", "s1\nv0\nL1\nE1")
                        .put("title", "旧单文件离线片")
                        .put("episode", "第1集")
                        .put("path", legacyFile.getAbsolutePath())
                        .put("state", DownloadManager.DONE)
                        .put("bytes", mux0.length)
                        .put("total", mux0.length);
        Files.write(
                storeJson.toPath(),
                ("[" + legacyItem.toString() + "]").getBytes(StandardCharsets.UTF_8));

        DownloadManager dm = createDownloadManager(dlRoot);
        try {
            // 2a. Verify existing single-file record remains readable & DONE
            List<DownloadManager.Task> loaded = dm.snapshot();
            check(
                    loaded.size() == 1
                            && loaded.get(0).state == DownloadManager.DONE
                            && new File(loaded.get(0).path).isFile()
                            && new File(loaded.get(0).path).length() == mux0.length,
                    "P2: existing single-file offline record remains readable & DONE");

            // 2b. Embedded muxed HLS -> single .ts file DONE
            DownloadManager.Task embTask =
                    enqueueAndWait(dm, "内嵌音轨样本", "E1", base + "/emb/master.m3u8");
            check(
                    embTask.state == DownloadManager.DONE
                            && embTask.path.endsWith(".ts")
                            && new File(embTask.path).isFile(),
                    "P2: embedded-audio HLS downloads cleanly to single .ts file");

            // 2c. Separated audio HLS with simulated audio segment failure -> FAILED -> resume ->
            // DONE!
            failAudioSeg1Once.set(1); // 403 is non-retryable, simulates mid-download failure
            DownloadManager.Task sepTask =
                    enqueueAndWait(dm, "分轨双语样本", "E1", base + "/sep/master.m3u8");
            check(
                    sepTask.state == DownloadManager.FAILED && sepTask.path.isEmpty(),
                    "P2: separated-audio segment failure marks FAILED (never muted DONE)");
            int v0HitsBeforeResume =
                    hitCounts.getOrDefault("/sep/v0.ts", new AtomicInteger()).get();
            int a0HitsBeforeResume =
                    hitCounts.getOrDefault("/sep/a0.ts", new AtomicInteger()).get();
            check(
                    v0HitsBeforeResume >= 1 && a0HitsBeforeResume >= 1,
                    "P2: partial video & audio segments cached prior to failure");

            // Resume task -> should reuse already-downloaded segments and succeed!
            dm.resume(sepTask.id);
            sepTask = waitForTerminal(dm, sepTask.id);
            check(
                    sepTask.state == DownloadManager.DONE
                            && sepTask.path.endsWith("master.m3u8")
                            && new File(sepTask.path).isFile(),
                    "P2: resumed separated-audio HLS completes to offline master.m3u8 bundle");
            int v0HitsAfterResume = hitCounts.getOrDefault("/sep/v0.ts", new AtomicInteger()).get();
            int a0HitsAfterResume = hitCounts.getOrDefault("/sep/a0.ts", new AtomicInteger()).get();
            check(
                    v0HitsAfterResume == v0HitsBeforeResume
                            && a0HitsAfterResume == a0HitsBeforeResume,
                    "P2: resume reuses cached video & audio segments without redownloading");

            // 2d. Missing audio playlist -> FAILED with explicit audio error
            DownloadManager.Task failAudio =
                    enqueueAndWait(dm, "缺音轨样本", "E1", base + "/fail-audio/master.m3u8");
            check(
                    failAudio.state == DownloadManager.FAILED && failAudio.error.contains("音轨"),
                    "P2: audio playlist 404 fails explicitly with audio error (never DONE)");

            // 2e. Unsupported SAMPLE-AES audio -> FAILED with explicit encryption reason
            DownloadManager.Task encAudio =
                    enqueueAndWait(dm, "加密音轨样本", "E1", base + "/sample-aes/master.m3u8");
            check(
                    encAudio.state == DownloadManager.FAILED
                            && encAudio.error.contains("SAMPLE-AES"),
                    "P2: unsupported SAMPLE-AES audio track fails with explicit reason");

            // Stop HTTP server completely (simulate zero network / airplane mode) and verify
            // local offline playlists have zero remote URLs, then write paths for python ffprobe!
            server.stop(0);
            String masterText = readUtf8(new File(sepTask.path));
            File bundleDir = new File(sepTask.path).getParentFile();
            String videoPlText = readUtf8(new File(bundleDir, "video.m3u8"));
            String audioPlText = readUtf8(new File(bundleDir, "audio.m3u8"));
            check(
                    !masterText.contains("http://")
                            && !videoPlText.contains("http://")
                            && !audioPlText.contains("http://")
                            && masterText.contains("LANGUAGE=\"zh\"")
                            && masterText.contains("URI=\"audio.m3u8\"")
                            && masterText.contains("video.m3u8"),
                    "P2: offline bundle playlists are 100% local-relative with zh default audio");

            // Export paths so run_batch3_mobile_checks.py runs real ffprobe/ffmpeg offline decode &
            // seek!
            Files.write(
                    new File(workDir, "p2-outputs.txt").toPath(),
                    (embTask.path + "\n" + sepTask.path + "\n").getBytes(StandardCharsets.UTF_8));
        } finally {
            server.stop(0);
        }
    }

    private static DownloadManager createDownloadManager(File dir) throws Exception {
        Context stubCtx =
                new android.content.ContextWrapper(null) {
                    @Override
                    public Context getApplicationContext() {
                        return this;
                    }

                    @Override
                    public File getFilesDir() {
                        return dir;
                    }

                    @Override
                    public File getExternalFilesDir(String type) {
                        return dir;
                    }
                };
        // Use package-private reflection or constructor if needed; DownloadManager(Context) is
        // private,
        // wait — let's check if we can instantiate via reflection safely in test!
        java.lang.reflect.Constructor<DownloadManager> ctor =
                DownloadManager.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        return ctor.newInstance(stubCtx);
    }

    private static DownloadManager.Task enqueueAndWait(
            DownloadManager dm, String title, String epName, String url) throws Exception {
        Cms.Site s = new Cms.Site();
        s.key = "test_site";
        s.name = "Test";
        s.api = url;
        Cms.Video v = new Cms.Video();
        v.id = title;
        v.title = title;
        Cms.Line line = new Cms.Line();
        line.name = "默认";
        Cms.Episode ep = new Cms.Episode();
        ep.name = epName;
        ep.url = url;
        line.episodes.add(ep);
        Set<String> existingIds = new HashSet<>();
        for (DownloadManager.Task prev : dm.snapshot()) existingIds.add(prev.id);
        dm.enqueue(s, v, line, java.util.Collections.singletonList(ep));
        String addedId = null;
        for (DownloadManager.Task cur : dm.snapshot()) {
            if (!existingIds.contains(cur.id)) {
                addedId = cur.id;
            }
        }
        if (addedId == null) throw new AssertionError("Failed to enqueue task: " + title);
        return waitForTerminal(dm, addedId);
    }

    private static DownloadManager.Task waitForTerminal(DownloadManager dm, String id)
            throws Exception {
        long deadline = System.currentTimeMillis() + 20_000L;
        while (System.currentTimeMillis() < deadline) {
            for (DownloadManager.Task t : dm.snapshot()) {
                if (id.equals(t.id)
                        && (t.state == DownloadManager.DONE
                                || t.state == DownloadManager.FAILED
                                || t.state == DownloadManager.PAUSED)) {
                    return t;
                }
            }
            Thread.sleep(40L);
        }
        throw new AssertionError("Download task timed out: " + id);
    }

    // -------------------------------------------------------------------------
    // P3: Community IntroDB v4 intro[]/credits[] skip timing & edge cases
    // -------------------------------------------------------------------------
    private static void testP3IntroDbV4Semantics(File srcRoot) throws Exception {
        // 1. Official v4 payload: 45-min episode (2,700,000 ms), credits start at 43:00 (2,580,000
        // ms)
        String v4Json =
                "{\"tvdb_id\":12345,\"kind\":\"media\","
                        + "\"intro\":[{\"start_ms\":30000,\"end_ms\":95000},{\"start_ms\":180000,\"end_ms\":210000}],"
                        + "\"credits\":[{\"start_ms\":2580000,\"end_ms\":null}]}";
        TmdbService.IntroTimestamps ts = TmdbService.parseIntroDbResponse(v4Json);
        check(
                ts != null && ts.intros.size() == 2 && ts.credits.size() == 1,
                "P3: parses official IntroDB v4 intro[] (2 ranges) & credits[] (open end_ms=null)");

        final long dur45m = 45L * 60_000L; // 2,700,000 ms
        IntroSkipEvaluator eval = new IntroSkipEvaluator();
        eval.resetForEpisode(101L, 0, 0);
        check(
                eval.applyCommunityTimestamps(101L, ts),
                "P3: applies timestamps for matching episode token");

        // Cold open (0..30s) must NOT skip early!
        IntroSkipEvaluator.Decision dColdOpen = eval.evaluate(10_000L, dur45m, true, true);
        check(
                dColdOpen.action == IntroSkipEvaluator.ACTION_NONE,
                "P3: cold open at 0:10 keeps playing (honors intro.start_ms=30s)");

        // Inside first intro [30s, 95s) -> skips to 95s!
        IntroSkipEvaluator.Decision dIntro1 = eval.evaluate(35_000L, dur45m, true, true);
        check(
                dIntro1.action == IntroSkipEvaluator.ACTION_SEEK && dIntro1.targetMs == 95_000L,
                "P3: skips first intro [30s,95s) cleanly to 95s");

        // CRITICAL execution-sheet regression: at 02:00 (120,000 ms) on 45-min episode with
        // community credits at 43:00 -> MUST keep playing (previously skipped at 02:00!)
        IntroSkipEvaluator.Decision dAt2Min = eval.evaluate(120_000L, dur45m, true, true);
        check(
                dAt2Min.action == IntroSkipEvaluator.ACTION_NONE,
                "P3: 45-min episode with credits at 43:00 keeps playing at 02:00");

        // Second intro range [180s, 210s) -> skips to 210s!
        IntroSkipEvaluator.Decision dIntro2 = eval.evaluate(185_000L, dur45m, true, true);
        check(
                dIntro2.action == IntroSkipEvaluator.ACTION_SEEK && dIntro2.targetMs == 210_000L,
                "P3: multi-range second intro [180s,210s) skips to 210s");

        // At 42:59 -> still playing; at 43:00 -> next episode!
        check(
                eval.evaluate(42L * 60_000L + 59_000L, dur45m, true, true).action
                        == IntroSkipEvaluator.ACTION_NONE,
                "P3: at 42:59 before credits keeps playing");
        IntroSkipEvaluator.Decision dCredits = eval.evaluate(43L * 60_000L, dur45m, true, true);
        check(
                dCredits.action == IntroSkipEvaluator.ACTION_NEXT_EPISODE,
                "P3: at 43:00 triggers next episode when hasNext=true & autoNext=true");

        // Last episode (hasNext=false) & autoNext=false: open-ended credits must NOT skip/break
        IntroSkipEvaluator evalLast = new IntroSkipEvaluator();
        evalLast.resetForEpisode(102L, 0, 0);
        evalLast.applyCommunityTimestamps(102L, ts);
        check(
                evalLast.evaluate(43L * 60_000L, dur45m, false, true).action
                        == IntroSkipEvaluator.ACTION_NONE,
                "P3: last episode (hasNext=false) continues cleanly through open-ended credits");

        IntroSkipEvaluator evalNoAuto = new IntroSkipEvaluator();
        evalNoAuto.resetForEpisode(103L, 0, 0);
        evalNoAuto.applyCommunityTimestamps(103L, ts);
        check(
                evalNoAuto.evaluate(43L * 60_000L, dur45m, true, false).action
                        == IntroSkipEvaluator.ACTION_NONE,
                "P3: autoNext=false continues cleanly through open-ended credits");

        // Empty/null bounds + mid-credits post-credits scene
        String boundaryJson =
                "{\"intro\":[{\"start_ms\":null,\"end_ms\":60000},{\"start_ms\":10000,\"end_ms\":null}],"
                        + "\"credits\":[{\"start_ms\":null,\"end_ms\":2700000},{\"start_ms\":2400000,\"end_ms\":2500000}]}";
        TmdbService.IntroTimestamps bTs = TmdbService.parseIntroDbResponse(boundaryJson);
        check(
                bTs != null
                        && bTs.intros.size() == 1
                        && bTs.intros.get(0).startMs == 0L
                        && bTs.intros.get(0).endMs == 60_000L
                        && bTs.credits.size() == 1
                        && bTs.credits.get(0).startMs == 2_400_000L
                        && bTs.credits.get(0).endMs == 2_500_000L,
                "P3: handles null bounds (intro start_ms=null->0, end_ms=null skipped; credits start_ms=null skipped)");
        IntroSkipEvaluator evalMid = new IntroSkipEvaluator();
        evalMid.resetForEpisode(104L, 0, 0);
        evalMid.applyCommunityTimestamps(104L, bTs);
        IntroSkipEvaluator.Decision dMid = evalMid.evaluate(2_410_000L, dur45m, false, false);
        check(
                dMid.action == IntroSkipEvaluator.ACTION_SEEK && dMid.targetMs == 2_500_000L,
                "P3: finite mid-credits seeks to post-credits scene even on last episode/autoNext=false");

        // Non-media v4 union discriminator rejected cleanly
        check(
                TmdbService.parseIntroDbResponse("{\"kind\":\"versions\",\"versions\":[]}") == null,
                "P3: non-media v4 discriminated union safely ignored");

        // Stale episode response after switching episodes rejected
        evalMid.resetForEpisode(105L, 0, 0);
        check(
                !evalMid.applyCommunityTimestamps(104L, ts),
                "P3: stale IntroDB response from previous episode rejected by episodeToken");

        // Manual SKIP_OUTRO remaining duration semantics preserved (90s remaining -> triggers at
        // 43:30)
        IntroSkipEvaluator evalManual = new IntroSkipEvaluator();
        evalManual.resetForEpisode(106L, 0, 90);
        check(
                evalManual.evaluate(120_000L, dur45m, true, true).action
                                == IntroSkipEvaluator.ACTION_NONE
                        && evalManual.evaluate(dur45m - 89_000L, dur45m, true, true).action
                                == IntroSkipEvaluator.ACTION_NEXT_EPISODE,
                "P3: manual SKIP_OUTRO uses remaining duration from end (45m-90s)");

        // Static wiring checks: fullscreen skips regardless of MINI_PROGRESS_BAR & offline skip
        // guard
        String overlaySrc = readUtf8(new File(srcRoot, "MobilePlayerOverlay.java"));
        int evalIdx = overlaySrc.indexOf("skipEvaluator.evaluate(");
        int miniIdx = overlaySrc.indexOf("boolean showMini =");
        check(
                evalIdx > 0
                        && miniIdx > evalIdx
                        && overlaySrc.contains("\"download\".equals(siteKey)"),
                "P3 wiring: MobilePlayerOverlay evaluates IntroDB skip independently of MINI_PROGRESS_BAR & skips offline download site");

        String inlineSrc =
                readUtf8(new File(srcRoot, "MobileInlinePlayer.java")).replaceAll("\\s+", " ");
        check(
                inlineSrc.contains("Math.max(1, epNum - idx) : epNum + 1")
                        && inlineSrc.contains(
                                "startEpisode(site, video, activeLine, next, tmdbId, isTv, seasonNum, nextNumber)"),
                "P3 wiring: MobileInlinePlayer.stepNextEpisode preserves tmdbId/isTv/seasonNum/epNum");
    }

    // -------------------------------------------------------------------------
    // P4: Administrator-managed MDBList settings, live token check & zero log leakage
    // -------------------------------------------------------------------------
    private static void testP4MdblistWordingAndSecrets(File srcRoot) throws Exception {
        String settings = readUtf8(new File(srcRoot, "MobileSettingsScreen.java"));
        String account = readUtf8(new File(srcRoot, "MobileAccountPage.java"));
        String ratings = readUtf8(new File(srcRoot, "TrackingRatingService.java"));
        String keyReader =
                ratings.substring(
                        ratings.indexOf("private static String mdblistKey("),
                        ratings.indexOf("static boolean hasMdblistKey("));
        check(
                settings.contains("MobileAccountPage.openMedia(a)")
                        && settings.contains("TmdbService.website(a).revision")
                        && account.contains("影视元数据由网站管理员统一配置，所有账号共用")
                        && !settings.contains("仅保存在本机加密偏好中")
                        && !settings.contains("SECRET_MDBLIST_API_KEY"),
                "P4: metadata settings point to the administrator-managed website configuration");
        check(
                keyReader.contains("TmdbService.website(a)")
                        && keyReader.contains("return w.listKey;")
                        && !keyReader.contains("getString("),
                "P4: MDBList consumes the website key without a local preferences fallback");

        final String testToken = "TEST_MDB_SECRET_987654";
        HttpServer mdbServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mdbServer.createContext(
                "/",
                (HttpExchange ex) -> {
                    String path = ex.getRequestURI().getPath();
                    String query = ex.getRequestURI().getQuery();
                    if ("/tmdb/movie/550".equals(path)
                            && query != null
                            && query.contains("apikey=" + testToken)) {
                        String body =
                                "{\"score\":88,\"ids\":{\"tmdb\":550,\"imdb\":\"tt0137523\"},"
                                        + "\"ratings\":[{\"source\":\"imdb\",\"value\":8.8},"
                                        + "{\"source\":\"tomatoes\",\"value\":93},"
                                        + "{\"source\":\"popcorn\",\"value\":96},"
                                        + "{\"source\":\"trakt\",\"value\":87}]}";
                        sendBytes(
                                ex, 200, "application/json", body.getBytes(StandardCharsets.UTF_8));
                    } else if ("/tmdb/movie/550".equals(path)
                            && query != null
                            && query.contains("apikey=RATE_LIMITED_KEY")) {
                        sendBytes(
                                ex,
                                429,
                                "application/json",
                                "{\"error\":\"Daily API limit exceeded!\"}"
                                        .getBytes(StandardCharsets.UTF_8));
                    } else if ("/".equals(path)) {
                        sendBytes(
                                ex,
                                200,
                                "application/json",
                                "{\"website\":\"https://api.mdblist.com\",\"documentation\":\"https://api.mdblist.com/docs/\"}"
                                        .getBytes(StandardCharsets.UTF_8));
                    } else {
                        sendBytes(
                                ex,
                                401,
                                "application/json",
                                "{\"error\":\"Invalid API key\"}".getBytes(StandardCharsets.UTF_8));
                    }
                });
        mdbServer.start();
        try {
            String baseUrl = "http://127.0.0.1:" + mdbServer.getAddress().getPort();
            String url = TrackingRatingService.buildMdblistUrl(baseUrl, testToken, 550, false);
            check(
                    url.startsWith(baseUrl + "/tmdb/movie/550?apikey="),
                    "P4: MDBList v1 URL uses /tmdb/movie/{id}?apikey= instead of deprecated root query");
            String raw = TmdbService.httpGet(url, java.util.Collections.emptyMap());
            TrackingRatingService.MultiRating rating = new TrackingRatingService.MultiRating();
            TrackingRatingService.parseMdblistResponse(raw, rating);
            check(
                    rating.mdblistScore == 88
                            && Math.abs(rating.imdb - 8.8) < 0.01
                            && rating.rottenTomatoes == 93
                            && rating.rtAudience == 96
                            && Math.abs(rating.trakt - 8.7) < 0.01
                            && rating.resolvedTmdbId == 550
                            && "tt0137523".equals(rating.imdbId),
                    "P4: MDBList v1 query succeeds and parses score/IMDb/RT/Popcorn/Trakt/ids");
            check(
                    TrackingRatingService.testMdblistConnectivity(baseUrl, testToken) == null,
                    "P4: MDBList connectivity test returns null on valid v1 key");
            String badKeyErr = TrackingRatingService.testMdblistConnectivity(baseUrl, "WRONG_KEY");
            check(
                    badKeyErr != null && badKeyErr.contains("API Key 无效"),
                    "P4: MDBList connectivity test distinguishes HTTP 401 invalid key from network failure");
            String rateErr =
                    TrackingRatingService.testMdblistConnectivity(baseUrl, "RATE_LIMITED_KEY");
            check(
                    rateErr != null && rateErr.contains("额度上限"),
                    "P4: MDBList connectivity test distinguishes HTTP 429 daily limit from network failure");
            String logs = AppLog.dump();
            check(!logs.contains(testToken), "P4: MDBList API token never appears in AppLog");
        } finally {
            mdbServer.stop(0);
        }
    }

    // -------------------------------------------------------------------------
    // P5: Low-space update resume + 200 / bad 206 / 416 / complete / digest / signer
    // -------------------------------------------------------------------------
    private static void testP5LowSpaceUpdateResume(File workDir) throws Exception {
        final long MIB = 1024L * 1024L;
        final long pkg100 = 100L * MIB;
        final long recv80 = 80L * MIB;

        // 1. Exact execution-sheet space math: 100 MiB pkg, 80 MiB received -> 50 MiB resumes, 30
        // MiB fails!
        check(
                UpdatePolicy.requiredFreeBytes(pkg100, recv80) == 36L * MIB,
                "P5: required free space for 100 MiB pkg with 80 MiB received is 36 MiB (20 + 16 reserve)");
        check(
                UpdatePolicy.hasEnoughSpace(50L * MIB, pkg100, recv80),
                "P5: 50 MiB usable space ALLOWS resuming 100 MiB pkg (80 MiB received)");
        check(
                !UpdatePolicy.hasEnoughSpace(30L * MIB, pkg100, recv80),
                "P5: 30 MiB usable space REJECTS resuming 100 MiB pkg (80 MiB received)");

        // 2. UpdatePolicy.resumeOffset: 200, valid 206, bad 206, 416, and mobile edition isolation
        check(
                UpdatePolicy.resumeOffset(80L, 200, null, 100L) == 0L,
                "P5: HTTP 200 restarts cleanly from offset 0");
        check(
                UpdatePolicy.resumeOffset(80L, 206, "bytes 80-99/100", 100L) == 80L,
                "P5: valid HTTP 206 resumes from offset 80");
        boolean bad206 = false;
        try {
            UpdatePolicy.resumeOffset(80L, 206, "bytes 0-99/100", 100L);
        } catch (IOException expected) {
            bad206 = expected.getMessage().contains("mismatch");
        }
        check(bad206, "P5: bad HTTP 206 Content-Range mismatch rejected");
        boolean got416 = false;
        try {
            UpdatePolicy.resumeOffset(80L, 416, null, 100L);
        } catch (IOException expected) {
            got416 = expected.getMessage().contains("416");
        }
        check(got416, "P5: HTTP 416 surfaced explicitly for partial reset");

        // Mobile channel check retained
        String mobileApkUrl = UpdatePolicy.artifact("0.7.1", true, testAbi());
        String tvApkUrl = UpdatePolicy.artifact("0.7.1", false, testAbi());
        String dummySha = sha256Hex("valid-mobile-apk".getBytes(StandardCharsets.UTF_8));
        UpdatePolicy.validate(
                101, "0.7.1", 23, 1024, dummySha, mobileApkUrl, false, "stable", true);
        boolean tvRejectedOnMobile = false;
        try {
            UpdatePolicy.validate(
                    101, "0.7.1", 23, 1024, dummySha, tvApkUrl, false, "stable", true);
        } catch (IllegalArgumentException expected) {
            tvRejectedOnMobile = true;
        }
        check(
                tvRejectedOnMobile,
                "P5: mobile channel accepts android-mobile and rejects android-tv");

        // 3. Full UpdateManager.downloadFile tests with real partial files & mock HTTP connector
        final byte[] fullPayload = new byte[100_000];
        for (int i = 0; i < fullPayload.length; i++) fullPayload[i] = (byte) ((i * 31) & 0xff);
        final String fullSha = sha256Hex(fullPayload);
        final JSONObject releaseJson =
                makeDedicatedMobileFeed("0.7.1", 101, 23).put("channel", "stable");
        releaseJson
                .getJSONObject("artifacts")
                .getJSONObject(testAbi())
                .put("size", fullPayload.length)
                .put("sha256", fullSha);
        final UpdateManager.Release release =
                new UpdateManager.Release(releaseJson, "stable", true);

        // 3a. 80% received + space = (remaining + 16 MiB + 1 MiB) -> RESUMES via 206 and succeeds!
        runUpdateScenario(
                new File(workDir, "u-resume-ok"),
                release,
                fullPayload,
                80_000,
                fullSha,
                20_000 + UpdatePolicy.SPACE_RESERVE_BYTES + 1024L,
                "206",
                false,
                (ok, err, mgr, seenOffsets) -> {
                    check(
                            ok && seenOffsets.contains(80_000L) && mgr.apk().isFile(),
                            "P5: downloadFile resumes from 80% partial file under low-but-sufficient space");
                });

        // 3b. 80% received + space = (remaining + 16 MiB - 1024) -> FAILS with
        // InsufficientSpaceException!
        runUpdateScenario(
                new File(workDir, "u-resume-low"),
                release,
                fullPayload,
                80_000,
                fullSha,
                20_000 + UpdatePolicy.SPACE_RESERVE_BYTES - 1024L,
                "206",
                false,
                (ok, err, mgr, seenOffsets) -> {
                    check(
                            !ok
                                    && err instanceof UpdateManager.InsufficientSpaceException
                                    && seenOffsets.isEmpty(),
                            "P5: downloadFile rejects resume when usable space < remaining + 16 MiB");
                });

        // 3c. Range returns HTTP 200 -> restarts from 0 and succeeds!
        runUpdateScenario(
                new File(workDir, "u-200-restart"),
                release,
                fullPayload,
                80_000,
                fullSha,
                fullPayload.length + UpdatePolicy.SPACE_RESERVE_BYTES,
                "200",
                false,
                (ok, err, mgr, seenOffsets) -> {
                    check(
                            ok && mgr.apk().isFile() && mgr.apk().length() == fullPayload.length,
                            "P5: Range returning HTTP 200 restarts cleanly from 0 and verifies SHA-256");
                });

        // 3d. Range returns HTTP 416 -> deletes stale part and retries cleanly from 0!
        runUpdateScenario(
                new File(workDir, "u-416-reset"),
                release,
                fullPayload,
                80_000,
                fullSha,
                fullPayload.length + UpdatePolicy.SPACE_RESERVE_BYTES,
                "416-then-200",
                false,
                (ok, err, mgr, seenOffsets) -> {
                    check(
                            ok
                                    && seenOffsets.contains(80_000L)
                                    && seenOffsets.contains(0L)
                                    && mgr.apk().isFile(),
                            "P5: HTTP 416 deletes stale partial file and retries cleanly from offset 0");
                });

        // 3e. Already-complete valid temp file (100% present) -> succeeds even with 1 MB free!
        runUpdateScenario(
                new File(workDir, "u-complete-valid"),
                release,
                fullPayload,
                100_000,
                fullSha,
                1024L * 1024L,
                "206",
                false,
                (ok, err, mgr, seenOffsets) -> {
                    check(
                            ok && seenOffsets.isEmpty() && mgr.apk().isFile(),
                            "P5: already-complete valid temp file verifies & installs without network or extra download space");
                });

        // 3f. Complete temp file with EXPIRED digest (corrupt bytes) -> deletes part & redownloads
        // from the process-specific CloudTV artifact.
        byte[] corruptFull = Arrays.copyOf(fullPayload, fullPayload.length);
        corruptFull[0] ^= 0x55;
        runUpdateScenario(
                new File(workDir, "u-expired-digest"),
                release,
                fullPayload,
                100_000,
                fullSha,
                fullPayload.length + UpdatePolicy.SPACE_RESERVE_BYTES,
                "200",
                false,
                corruptFull,
                (ok, err, mgr, seenOffsets) -> {
                    check(
                            ok && seenOffsets.contains(0L) && mgr.apk().isFile(),
                            "P5: expired/corrupt complete temp file is discarded and re-downloaded from source[0]");
                });

        runUpdateScenario(
                new File(workDir, "u-same-abi-retry"),
                release,
                fullPayload,
                0,
                fullSha,
                fullPayload.length + UpdatePolicy.SPACE_RESERVE_BYTES,
                "retry-once",
                false,
                (ok, err, mgr, offsets) ->
                        check(
                                ok
                                        && offsets.equals(Arrays.asList(0L, 0L))
                                        && mgr.apk().isFile()
                                        && fullSha.equals(UpdateManager.sha(mgr.apk())),
                                "P5: transient failure retries the same verified CloudTV release once"));
        // 3g. Bad signature -> rejected, temp deleted, release.apk NOT created!
        runUpdateScenario(
                new File(workDir, "u-bad-signer"),
                release,
                fullPayload,
                100_000,
                fullSha,
                fullPayload.length + UpdatePolicy.SPACE_RESERVE_BYTES,
                "200",
                true,
                (ok, err, mgr, seenOffsets) -> {
                    check(
                            !ok
                                    && err != null
                                    && "signer".equals(err.getMessage())
                                    && !mgr.apk().exists(),
                            "P5: bad signature fails verification and never promotes release.apk");
                });
    }

    interface ScenarioCheck {
        void verify(boolean ok, Exception err, UpdateManager mgr, List<Long> seenOffsets)
                throws Exception;
    }

    private static void runUpdateScenario(
            File dir,
            UpdateManager.Release release,
            byte[] validPayload,
            int initialBytes,
            String partialSha,
            long usableSpace,
            String mode,
            boolean failSigner,
            ScenarioCheck checkFn)
            throws Exception {
        byte[] initData = initialBytes > 0 ? Arrays.copyOf(validPayload, initialBytes) : null;
        runUpdateScenario(
                dir,
                release,
                validPayload,
                initialBytes,
                partialSha,
                usableSpace,
                mode,
                failSigner,
                initData,
                checkFn);
    }

    private static void runUpdateScenario(
            File dir,
            UpdateManager.Release release,
            byte[] validPayload,
            int initialBytes,
            String partialSha,
            long usableSpace,
            String mode,
            boolean failSigner,
            byte[] initialContent,
            ScenarioCheck checkFn)
            throws Exception {
        dir.mkdirs();
        File cacheDir = new File(dir, "cache");
        File updatesDir = new File(cacheDir, "updates");
        updatesDir.mkdirs();
        MapPrefs prefs = new MapPrefs();
        if (initialContent != null && initialContent.length > 0) {
            Files.write(new File(updatesDir, "release.part").toPath(), initialContent);
            prefs.edit().putString("partial_sha", partialSha).apply();
        }
        Context stubCtx =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return cacheDir;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        final java.util.List<Long> seenOffsets = new java.util.ArrayList<>();
        UpdateManager.Connector mockConn =
                (address, offset) -> {
                    seenOffsets.add(offset);
                    if (release.downloads.length != 1 || !address.equals(release.url))
                        throw new AssertionError("Unexpected mobile artifact " + address);
                    if ("retry-once".equals(mode) && seenOffsets.size() == 1)
                        throw new IOException("temporary outage");
                    if ("416-then-200".equals(mode) && offset > 0) {
                        return mockHttpConnection(416, null, -1, new byte[0]);
                    }
                    if ("206".equals(mode) && offset > 0) {
                        byte[] tail =
                                Arrays.copyOfRange(validPayload, (int) offset, validPayload.length);
                        String cr =
                                "bytes "
                                        + offset
                                        + "-"
                                        + (validPayload.length - 1)
                                        + "/"
                                        + validPayload.length;
                        return mockHttpConnection(206, cr, tail.length, tail);
                    }
                    return mockHttpConnection(200, null, validPayload.length, validPayload);
                };
        UpdateManager.ApkVerifier mockVerifier =
                (c, file, r) -> {
                    if (file.length() != r.size || !UpdateManager.sha(file).equals(r.sha)) {
                        throw new IOException("digest");
                    }
                    if (failSigner) {
                        throw new IOException("signer");
                    }
                };
        UpdateManager mgr =
                new UpdateManager(stubCtx, prefs, mockConn, d -> usableSpace, mockVerifier);
        Exception caught = null;
        boolean ok = false;
        try {
            mgr.downloadFile(release);
            ok = true;
        } catch (Exception e) {
            caught = e;
        } finally {
            mgr.worker.shutdownNow();
        }
        checkFn.verify(ok, caught, mgr, seenOffsets);
    }

    private static HttpURLConnection mockHttpConnection(
            final int status, final String contentRange, final long contentLen, final byte[] body)
            throws IOException {
        return new HttpURLConnection(new URL(UpdatePolicy.artifact("0.7.1", true, testAbi()))) {
            @Override
            public void disconnect() {}

            @Override
            public boolean usingProxy() {
                return false;
            }

            @Override
            public void connect() {}

            @Override
            public int getResponseCode() {
                return status;
            }

            @Override
            public String getHeaderField(String name) {
                if ("Content-Range".equalsIgnoreCase(name)) return contentRange;
                if ("Content-Length".equalsIgnoreCase(name) && contentLen >= 0) {
                    return Long.toString(contentLen);
                }
                return null;
            }

            @Override
            public int getContentLength() {
                return (int) contentLen;
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(body);
            }
        };
    }

    private static void sendBytes(HttpExchange ex, int status, String contentType, byte[] data)
            throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, data.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(data);
        }
    }

    private static String readUtf8(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return sb.toString();
    }

    private static void testP6JujuFourPanHistoryAndPlaceholderGuard(File srcRoot) throws Exception {
        check(
                Cms.Site.isGenericPlaceholderVodId("")
                        && Cms.Site.isGenericPlaceholderVodId("0")
                        && Cms.Site.isGenericPlaceholderVodId("1")
                        && Cms.Site.isGenericPlaceholderVodId("  0 ")
                        && !Cms.Site.isGenericPlaceholderVodId(
                                "https://pan.quark.cn/s/abc123def456")
                        && !Cms.Site.isGenericPlaceholderVodId("vod_real_42"),
                "P6: Cms.Site.isGenericPlaceholderVodId distinguishes generic placeholders from real share IDs");

        Cms.Site juju = new Cms.Site();
        juju.key = "s_juju";
        juju.name = "聚剧|四盘";
        juju.api = "csp_S_zps";
        check(
                juju.isNetdiskSite(),
                "P6: Cms.Site.isNetdiskSite identifies 聚剧|四盘 / csp_S_zps as netdisk-class site");

        String cleaned = HistoryResumeMatcher.cleanSearchTitle("庆余年 第二季 [4K HDR]");
        check(
                "庆余年 第二季".equals(cleaned),
                "P6: HistoryResumeMatcher.cleanSearchTitle strips quality brackets cleanly");

        WatchHistory.Entry entry = new WatchHistory.Entry();
        entry.site = "s_juju";
        entry.id = "0";
        entry.title = "庆余年 第二季";
        entry.line = "夸克4K";
        entry.episode = "第1集";
        entry.shareUrl = "https://pan.quark.cn/s/abc123def456";
        entry.updated = 123456L;
        JSONObject safeJson = entry.json();
        List<WatchHistory.Entry> decodedList = WatchHistory.read("[" + safeJson.toString() + "]");
        WatchHistory.Entry decoded = decodedList.isEmpty() ? null : decodedList.get(0);
        check(
                decoded != null && "https://pan.quark.cn/s/abc123def456".equals(decoded.shareUrl),
                "P6: WatchHistory.Entry preserves clean public netdisk shareUrl across JSON round-trip");

        WatchHistory.Entry signed = new WatchHistory.Entry();
        signed.site = "s_juju";
        signed.id = "0";
        signed.title = "测试";
        signed.shareUrl = "http://127.0.0.1:8080/proxy?token=secret123";
        JSONObject strippedJson = signed.json();
        List<WatchHistory.Entry> strippedList =
                WatchHistory.read("[" + strippedJson.toString() + "]");
        WatchHistory.Entry decodedStripped = strippedList.isEmpty() ? null : strippedList.get(0);
        check(
                !strippedJson.has("shareUrl")
                        && decodedStripped != null
                        && decodedStripped.shareUrl.isEmpty(),
                "P6: WatchHistory.Entry strips non-shareUrl / signed proxy URLs before persistence");

        String detailSrc = readUtf8(new File(srcRoot, "MobileDetailScreen.java"));
        int recovery = detailSrc.indexOf("trySameSiteRecoverRef[0] =");
        String sameSite =
                detailSrc.substring(
                        recovery,
                        detailSrc.indexOf(
                                "if (ready == null && MobileCuratedDiscovery.isCuratedSite(s))",
                                recovery));
        check(
                sameSite.contains("MobileHistoryRecovery.sameWork(openingBookmark, finalVideo)")
                        && sameSite.contains(
                                "HistoryResumeMatcher.matchEpisode(finalVideo, openingBookmark) != null")
                        && sameSite.contains("a.historyFallbackBookmark = rebound")
                        && !sameSite.contains("enqueueUpsert"),
                "P6: same-site recovery binds the matching work and episode without saving before playback");
    }

    public static void main(String[] args) throws Exception {
        File mediaDir = new File(args[0]);
        File workDir = new File(args[1]);
        File srcRoot = new File(args[2]);
        if (args.length == 4 && "--updates-only".equals(args[3])) {
            testP5LowSpaceUpdateResume(workDir);
            testP7UpdaterFalseUpToDateAndAutoCheck(workDir, srcRoot);
            System.out.println(checks + " mobile updater checks passed, ABI " + testAbi());
            return;
        }
        testP1EngineAndLifecycle(srcRoot);
        testP2HlsSeparatedAudio(mediaDir, workDir);
        testP3IntroDbV4Semantics(srcRoot);
        testP4MdblistWordingAndSecrets(srcRoot);
        testP5LowSpaceUpdateResume(workDir);
        testP6JujuFourPanHistoryAndPlaceholderGuard(srcRoot);
        testP7UpdaterFalseUpToDateAndAutoCheck(workDir, srcRoot);
        System.out.println(checks + " Batch 3 mobile checks passed");
        System.exit(0);
    }

    private static void awaitUpdateIdle(UpdateManager mgr) throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        while (mgr.busy && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L);
        }
        if (mgr.busy) throw new AssertionError("UpdateManager remained busy");
    }

    private static UpdateManager.PackageEnv fakePackageEnv(
            final int code, final String version, final boolean mobile, final int sdkInt) {
        return new UpdateManager.PackageEnv() {
            @Override
            public int installedCode(Context c) {
                return code;
            }

            @Override
            public String installedVersion(Context c) {
                return version;
            }

            @Override
            public boolean mobileEdition(Context c) {
                return mobile;
            }

            @Override
            public int sdkInt() {
                return sdkInt;
            }
        };
    }

    private static String testAbi() {
        return android.os.Process.is64Bit() ? "arm64-v8a" : "armeabi-v7a";
    }

    private static JSONObject makeDedicatedMobileFeed(String version, int code, int minSdk)
            throws Exception {
        JSONObject artifacts = new JSONObject();
        for (String abi : new String[] {"arm64-v8a", "armeabi-v7a"}) {
            artifacts.put(
                    abi,
                    new JSONObject()
                            .put("size", 1024L)
                            .put(
                                    "sha256",
                                    new String(new char[64])
                                            .replace('\0', "arm64-v8a".equals(abi) ? 'a' : 'b'))
                            .put("url", UpdatePolicy.artifact(version, true, abi)));
        }
        return new JSONObject()
                .put("schema", 2)
                .put("channel", "preview")
                .put("platform", "android-mobile")
                .put("versionName", version)
                .put("versionCode", code)
                .put("minSdk", minSdk)
                .put("artifacts", artifacts)
                .put("notes", "Mobile " + version);
    }

    private static void testP7UpdaterFalseUpToDateAndAutoCheck(File workDir, File srcRoot)
            throws Exception {
        File base = new File(workDir, "p7-updater");
        base.mkdirs();

        // 7a. Dedicated feeds fail transiently -> MUST NOT fall back to frozen 0.5.0 preview.json
        //     and MUST report CHECK_FAILED instead of false "up to date", preserving cached offer.
        File dirA = new File(base, "legacy-skip");
        dirA.mkdirs();
        Context ctxA =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return dirA;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        MapPrefs prefsA = new MapPrefs();
        prefsA.edit().putInt("installed_code", 130).apply();
        final List<String> requestedA = new java.util.ArrayList<>();
        List<String> onlyPreview = Arrays.asList(UpdatePolicy.feeds("preview", true));
        UpdateManager mgrA =
                new UpdateManager(
                        ctxA,
                        prefsA,
                        (address, offset) -> {
                            requestedA.add(address);
                            throw new IOException("temporary feed failure");
                        },
                        File::getUsableSpace,
                        (c, f, r) -> {},
                        fakePackageEnv(130, "0.7.30", true, 35));
        try {
            check(
                    mgrA.checkState == UpdateManager.CHECK_IDLE && mgrA.shouldAutoCheckOnOpen(),
                    "P7: fresh UpdateManager starts CHECK_IDLE and auto-checks on screen open");
            mgrA.check(true);
            awaitUpdateIdle(mgrA);
            check(
                    requestedA.equals(onlyPreview)
                            && mgrA.checkState == UpdateManager.CHECK_FAILED
                            && !mgrA.message.contains("最新")
                            && mgrA.shouldAutoCheckOnOpen(),
                    "P7: modern client never falls back to frozen 0.5.0 preview.json and marks CHECK_FAILED");
        } finally {
            mgrA.worker.shutdownNow();
        }

        // 7a2. Cached offer exists + dedicated feeds fail transiently -> offer preserved,
        //      checkState remains CHECK_UPDATE_AVAILABLE, legacy feed still never requested.
        File dirA2 = new File(base, "legacy-skip-preserve");
        dirA2.mkdirs();
        Context ctxA2 =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return dirA2;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        MapPrefs prefsA2 = new MapPrefs();
        prefsA2.edit()
                .putInt("installed_code", 130)
                .putString("metadata", makeDedicatedMobileFeed("0.7.31", 131, 23).toString())
                .apply();
        final List<String> requestedA2 = new java.util.ArrayList<>();
        UpdateManager mgrA2 =
                new UpdateManager(
                        ctxA2,
                        prefsA2,
                        (address, offset) -> {
                            requestedA2.add(address);
                            throw new IOException("offline");
                        },
                        File::getUsableSpace,
                        (c, f, r) -> {},
                        fakePackageEnv(130, "0.7.30", true, 35));
        try {
            check(
                    mgrA2.available != null
                            && mgrA2.checkState == UpdateManager.CHECK_UPDATE_AVAILABLE
                            && mgrA2.shouldAutoCheckOnOpen(),
                    "P7: disk-restored offer starts CHECK_UPDATE_AVAILABLE and refreshes once on open");
            mgrA2.checkOnScreenOpen();
            awaitUpdateIdle(mgrA2);
            check(
                    requestedA2.equals(onlyPreview)
                            && mgrA2.available != null
                            && "0.7.31".equals(mgrA2.available.version)
                            && mgrA2.checkState == UpdateManager.CHECK_UPDATE_AVAILABLE,
                    "P7: transient offline recheck preserves cached offer and never falls back to legacy feed");
        } finally {
            mgrA2.worker.shutdownNow();
        }

        // 7a3. An obsolete schema from the current endpoint must fail even on an old client.
        byte[] oldSchema =
                makeDedicatedMobileFeed("0.7.31", 131, 23)
                        .put("schema", 1)
                        .toString()
                        .getBytes(StandardCharsets.UTF_8);
        File dirA3 = new File(base, "legacy-old-device");
        dirA3.mkdirs();
        Context ctxA3 =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return dirA3;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        UpdateManager mgrA3 =
                new UpdateManager(
                        ctxA3,
                        new MapPrefs(),
                        (address, offset) -> {
                            return mockHttpConnection(200, null, oldSchema.length, oldSchema);
                        },
                        File::getUsableSpace,
                        (c, f, r) -> {},
                        fakePackageEnv(50, "0.5.0", true, 35));
        try {
            mgrA3.check(true);
            awaitUpdateIdle(mgrA3);
            check(
                    mgrA3.checkState == UpdateManager.CHECK_FAILED && mgrA3.available == null,
                    "P7: schema 1 cannot advertise a new package to an older installation");
        } finally {
            mgrA3.worker.shutdownNow();
        }

        // 7b. Dedicated feed confirms up-to-date -> CHECK_UP_TO_DATE + 30s open recheck cooldown
        File dirB = new File(base, "up-to-date");
        dirB.mkdirs();
        Context ctxB =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return dirB;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        byte[] sameVerBytes =
                makeDedicatedMobileFeed("0.7.31", 131, 23)
                        .toString()
                        .getBytes(StandardCharsets.UTF_8);
        UpdateManager mgrB =
                new UpdateManager(
                        ctxB,
                        new MapPrefs(),
                        (address, offset) ->
                                mockHttpConnection(200, null, sameVerBytes.length, sameVerBytes),
                        File::getUsableSpace,
                        (c, f, r) -> {},
                        fakePackageEnv(131, "0.7.31", true, 35));
        try {
            mgrB.check(true);
            awaitUpdateIdle(mgrB);
            long now = System.currentTimeMillis();
            check(
                    mgrB.checkState == UpdateManager.CHECK_UP_TO_DATE
                            && mgrB.available == null
                            && mgrB.message.contains("当前已是最新版本")
                            && !mgrB.shouldAutoCheckOnOpen(now + 5_000L)
                            && mgrB.shouldAutoCheckOnOpen(
                                    now + UpdateManager.OPEN_RECHECK_COOLDOWN_MS + 1_000L)
                            && mgrB.shouldAutoCheckOnOpen(now - 5_000L),
                    "P7: verified up-to-date honors 30s open cooldown and handles backwards wall-clock jump");
            check(
                    !mgrB.setChannel("mirror") && !mgrB.shouldAutoCheckOnOpen(now + 5_000L),
                    "P7: unknown channels preserve existing cooldown");
            check(
                    mgrB.setChannel("stable")
                            && "stable".equals(mgrB.channel())
                            && mgrB.shouldAutoCheckOnOpen(now + 5_000L),
                    "P7: changing channel clears cooldown for immediate recheck");
            // Explicit "off" mode suppresses auto-check on open
            mgrB.setMode("off");
            check(
                    !mgrB.shouldAutoCheckOnOpen(now + 60_000L),
                    "P7: manual-only ('off') update mode suppresses auto-check on open");
        } finally {
            mgrB.worker.shutdownNow();
        }

        // 7c. Upgrade constructor (code > old) clears last_attempt, metadata, partial_sha,
        // release.apk & release.part
        File dirC = new File(base, "upgrade-clean");
        File updatesDirC = new File(dirC, "updates");
        updatesDirC.mkdirs();
        File oldApk = new File(updatesDirC, "release.apk");
        File oldPart = new File(updatesDirC, "release.part");
        Files.write(oldApk.toPath(), "apk".getBytes(StandardCharsets.UTF_8));
        Files.write(oldPart.toPath(), "part".getBytes(StandardCharsets.UTF_8));
        MapPrefs prefsC = new MapPrefs();
        prefsC.edit()
                .putInt("installed_code", 130)
                .putLong("last_attempt", System.currentTimeMillis())
                .putString("metadata", makeDedicatedMobileFeed("0.7.31", 131, 23).toString())
                .putString("download_sha", "aaa")
                .putString("partial_sha", "bbb")
                .putInt("pending_code", 131)
                .apply();
        Context ctxC =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return dirC;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        UpdateManager mgrC =
                new UpdateManager(
                        ctxC,
                        prefsC,
                        (address, offset) -> {
                            throw new IOException("unused");
                        },
                        File::getUsableSpace,
                        (c, f, r) -> {},
                        fakePackageEnv(131, "0.7.31", true, 35));
        try {
            check(
                    !oldApk.exists()
                            && !oldPart.exists()
                            && !prefsC.contains("last_attempt")
                            && !prefsC.contains("metadata")
                            && !prefsC.contains("download_sha")
                            && !prefsC.contains("partial_sha")
                            && !prefsC.contains("pending_code")
                            && mgrC.available == null
                            && mgrC.checkState == UpdateManager.CHECK_IDLE
                            && mgrC.shouldAutoCheckOnOpen(),
                    "P7: post-upgrade constructor sweeps stale prefs/files including last_attempt and allows immediate check");
        } finally {
            mgrC.worker.shutdownNow();
        }

        // 7d. Incompatible minSdk -> CHECK_INCOMPATIBLE (not CHECK_UP_TO_DATE)
        File dirD = new File(base, "incompat");
        dirD.mkdirs();
        Context ctxD =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return dirD;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        byte[] highSdkBytes =
                makeDedicatedMobileFeed("0.7.32", 132, 36)
                        .toString()
                        .getBytes(StandardCharsets.UTF_8);
        UpdateManager mgrD =
                new UpdateManager(
                        ctxD,
                        new MapPrefs(),
                        (address, offset) ->
                                mockHttpConnection(200, null, highSdkBytes.length, highSdkBytes),
                        File::getUsableSpace,
                        (c, f, r) -> {},
                        fakePackageEnv(131, "0.7.31", true, 31));
        try {
            mgrD.check(true);
            awaitUpdateIdle(mgrD);
            check(
                    mgrD.checkState == UpdateManager.CHECK_INCOMPATIBLE && mgrD.available == null,
                    "P7: incompatible minSdk sets CHECK_INCOMPATIBLE instead of CHECK_UP_TO_DATE");
        } finally {
            mgrD.worker.shutdownNow();
        }

        // 7e. Newer offer found via checkOnScreenOpen in "download" mode -> discovers offer
        //     without unsolicited download; 5m offer cooldown & backwards clock; ready() blocks
        // recheck.
        File dirE = new File(base, "offer-cooldown");
        dirE.mkdirs();
        Context ctxE =
                new android.content.ContextWrapper(null) {
                    @Override
                    public File getCacheDir() {
                        return dirE;
                    }

                    @Override
                    public String getPackageName() {
                        return "com.cloud.movie";
                    }
                };
        JSONObject offerJson = makeDedicatedMobileFeed("0.7.32", 132, 23);
        byte[] offerBytes = offerJson.toString().getBytes(StandardCharsets.UTF_8);
        MapPrefs prefsE = new MapPrefs();
        prefsE.edit().putString("mode", "download").apply();
        final int[] apkRequestsE = {0};
        UpdateManager mgrE =
                new UpdateManager(
                        ctxE,
                        prefsE,
                        (address, offset) -> {
                            if (address.endsWith(".apk")) apkRequestsE[0]++;
                            return mockHttpConnection(200, null, offerBytes.length, offerBytes);
                        },
                        File::getUsableSpace,
                        (c, f, r) -> {},
                        fakePackageEnv(131, "0.7.31", true, 35));
        try {
            mgrE.checkOnScreenOpen();
            awaitUpdateIdle(mgrE);
            long now = System.currentTimeMillis();
            check(
                    apkRequestsE[0] == 0
                            && mgrE.checkState == UpdateManager.CHECK_UPDATE_AVAILABLE
                            && mgrE.available != null
                            && "0.7.32".equals(mgrE.available.version)
                            && !mgrE.shouldAutoCheckOnOpen(now + 10_000L)
                            && mgrE.shouldAutoCheckOnOpen(now - 5_000L)
                            && mgrE.shouldAutoCheckOnOpen(
                                    now + UpdateManager.OFFER_RECHECK_COOLDOWN_MS + 1_000L),
                    "P7: checkOnScreenOpen skips unsolicited download in download mode and honors 5m/backwards-clock rules");
            // Simulate verified downloaded APK on disk -> ready() must block auto-recheck on open
            File readyApk = mgrE.apk();
            readyApk.getParentFile().mkdirs();
            Files.write(readyApk.toPath(), new byte[1024]);
            prefsE.edit()
                    .putString(
                            "download_sha",
                            offerJson
                                    .getJSONObject("artifacts")
                                    .getJSONObject(testAbi())
                                    .getString("sha256"))
                    .apply();
            check(
                    mgrE.ready()
                            && !mgrE.shouldAutoCheckOnOpen(
                                    now + UpdateManager.OFFER_RECHECK_COOLDOWN_MS + 60_000L),
                    "P7: downloaded & verified update package suppresses auto-recheck on open");
        } finally {
            mgrE.worker.shutdownNow();
        }

        // 7f. UpdateScreen / MainActivity / MobileRootShell / MobileSettingsScreen wiring guards
        String screenSrc = readUtf8(new File(srcRoot, "UpdateScreen.java"));
        String mainSrc = readUtf8(new File(srcRoot, "MainActivity.java"));
        String shellSrc = readUtf8(new File(srcRoot, "MobileRootShell.java"));
        String settingsSrc = readUtf8(new File(srcRoot, "MobileSettingsScreen.java"));
        check(
                screenSrc.contains("updates.shouldAutoCheckOnOpen()")
                        && screenSrc.contains("updates.checkOnScreenOpen()")
                        && screenSrc.contains("a.updateScreen != this")
                        && screenSrc.contains("UpdateManager.CHECK_UP_TO_DATE")
                        && screenSrc.contains("UpdateManager.CHECK_FAILED")
                        && screenSrc.contains("UpdateManager.CHECK_INCOMPATIBLE")
                        && !screenSrc.contains("已安装当前版本")
                        && mainSrc.contains("updateScreen = null;")
                        && mainSrc.contains("MobileSettingsScreen.refreshUpdateBadges(this);")
                        && shellSrc.contains("a.updateScreen = null;")
                        && shellSrc.contains("MobileSettingsScreen.refreshUpdateBadges(a);")
                        && settingsSrc.contains("refreshUpdateBadges("),
                "P7: UpdateScreen auto-checks safely, guards detached lifecycle, and refreshes Settings badges live");
    }
}
