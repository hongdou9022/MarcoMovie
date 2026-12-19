package com.pilipala.marcomovie;

import android.app.ActivityManager;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Redesigned Playback Media Info sheet for Android Mobile.
 *
 * <p>Displays 100% real runtime telemetry across 5 structured cards (视频信号, 解码与渲染, 音频链路,
 * 网络与缓冲, 设备与屏幕) with 1 Hz live refresh, real-parameter badge strip, 4-tile live header,
 * responsive 1-col portrait / 2-col landscape Bento grid, and one-tap clipboard export.
 */
final class MobilePlaybackDetailsSheet {
    private static final long REFRESH_INTERVAL_MS = 1000L;

    private MobilePlaybackDetailsSheet() {}

    static Dialog show(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Episode ep,
            final MoviePlayer activePlayer,
            final VideoOutput surface,
            final String trackSelectionRecord,
            final Runnable onDismissExtra) {
        if (a == null || a.isFinishing()) return null;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final boolean landscape = isLandscape(a);

        final Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        final boolean reduceTransparency =
                a.mobilePrefs().getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        int bgColor = reduceTransparency ? 0xF712151E : 0xEB12151E;
        int cardBgColor = reduceTransparency ? 0xFF1A1F2C : 0xCC1B2030;

        LinearLayout root = a.vertical();
        root.setTag(MobileBottomSheet.DRAWER_TAG);
        GradientDrawable rootBg = a.bg(bgColor, landscape ? 18f : 22f);
        rootBg.setStroke(MobileTheme.hairlinePx(a), 0x2BFFFFFF);
        root.setBackground(rootBg);
        root.setPadding(a.dp(16), a.dp(14), a.dp(16), a.dp(16));

        // Top drag handle in portrait
        if (!landscape) {
            View pill = new View(a);
            pill.setBackground(a.bg(0x40FFFFFF, 999f));
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(a.dp(36), a.dp(4));
            pillLp.gravity = Gravity.CENTER_HORIZONTAL;
            pillLp.bottomMargin = a.dp(10);
            root.addView(pill, pillLp);
        }

        // Header bar: title + live dot + copy + close
        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = a.vertical();
        final TextView titleTv = a.text("播放媒体信息", 16f, 0xFFF4F6FA);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(titleTv);

        final TextView stateTv = a.text("采样实时参数中…", 11.5f, 0xFFB0BCD0);
        stateTv.setSingleLine(true);
        stateTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = a.dp(2);
        titleCol.addView(stateTv, stLp);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        final MobilePlaybackTelemetry.Snapshot[] latestSnap = new MobilePlaybackTelemetry.Snapshot[1];

        TextView copyBtn = buildActionPill(a, "复制参数", p.accent, 0xFF0E1117);
        copyBtn.setOnClickListener(
                v -> {
                    MobilePlaybackTelemetry.Snapshot snap = latestSnap[0];
                    if (snap == null) return;
                    try {
                        ClipboardManager cm =
                                (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(
                                    ClipData.newPlainText("播放媒体信息", snap.toPlainText()));
                            a.toast("已复制完整播放参数");
                        }
                    } catch (Throwable ignored) {
                    }
                });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(-2, -2);
        copyLp.leftMargin = a.dp(8);
        header.addView(copyBtn, copyLp);

        TextView closeBtn = buildActionPill(a, "关闭", 0x26FFFFFF, 0xFFE6ECF5);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(-2, -2);
        closeLp.leftMargin = a.dp(6);
        header.addView(closeBtn, closeLp);

        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // Real-parameter badge strip (horizontal scroll)
        HorizontalScrollView badgeScroll = new HorizontalScrollView(a);
        badgeScroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout badgeRow = a.row();
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);
        badgeScroll.addView(badgeRow);
        LinearLayout.LayoutParams bsLp = new LinearLayout.LayoutParams(-1, -2);
        bsLp.topMargin = a.dp(10);
        root.addView(badgeScroll, bsLp);

        // 4 live metric tiles row
        final LinearLayout tilesRow = a.row();
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(-1, -2);
        trLp.topMargin = a.dp(10);
        root.addView(tilesRow, trLp);

        // Scrollable 5 parameter cards container
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        final LinearLayout cardsContainer = a.vertical();
        sv.addView(cardsContainer, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        svLp.topMargin = a.dp(10);
        root.addView(sv, svLp);

        // Sampling state for 1 Hz FPS & UID network speed delta + cached static device info
        final long[] prevRenderedFrames = {-1L};
        final long[] prevSampleMs = {0L};
        final long startUidRx = safeUidRxBytes();
        final long[] prevUidRx = {startUidRx};
        final StaticDeviceSnapshot staticDev = collectStaticDeviceSnapshot(a);
        final AsyncMemSnapshot asyncMem = new AsyncMemSnapshot();
        final long[] lastMemSampleMs = {0L};
        final java.util.concurrent.atomic.AtomicBoolean memSampling =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final ViewBindState bindState = new ViewBindState();

        final Runnable[] refreshTask = new Runnable[1];
        final Handler uiHandler = new Handler(Looper.getMainLooper());

        refreshTask[0] =
                () -> {
                    if (!dialog.isShowing() || a.isFinishing() || a.isDestroyed()) return;
                    if (!a.foreground) {
                        uiHandler.postDelayed(refreshTask[0], REFRESH_INTERVAL_MS);
                        return;
                    }
                    MoviePlayer mp = a.player != null ? a.player : activePlayer;
                    JSONObject diag = mp != null ? mp.decoderDiagnostics() : new JSONObject();

                    long nowMs = SystemClock.elapsedRealtime();
                    if (nowMs - lastMemSampleMs[0] >= 2000L
                            && memSampling.compareAndSet(false, true)) {
                        lastMemSampleMs[0] = nowMs;
                        a.worker.execute(
                                () -> {
                                    try {
                                        sampleMemoryAsync(a, asyncMem);
                                    } finally {
                                        memSampling.set(false);
                                    }
                                });
                    }
                    double measuredFps = -1.0;
                    long curRendered = diag.optLong("video_rendered", -1L);
                    if (curRendered >= 0L && prevRenderedFrames[0] >= 0L && prevSampleMs[0] > 0L) {
                        long dt = nowMs - prevSampleMs[0];
                        long df = curRendered - prevRenderedFrames[0];
                        if (dt >= 400L && df >= 0L) {
                            measuredFps = (df * 1000.0) / dt;
                        }
                    }
                    if (curRendered >= 0L) prevRenderedFrames[0] = curRendered;

                    long curUidRx = safeUidRxBytes();
                    long netSpeedBps = -1L;
                    if (curUidRx >= 0L && prevUidRx[0] >= 0L && prevSampleMs[0] > 0L) {
                        long dt = nowMs - prevSampleMs[0];
                        long dBytes = curUidRx - prevUidRx[0];
                        if (dt >= 400L && dBytes >= 0L) {
                            netSpeedBps = (dBytes * 1000L) / dt;
                        }
                    }
                    if (curUidRx >= 0L) prevUidRx[0] = curUidRx;
                    prevSampleMs[0] = nowMs;

                    MobilePlaybackTelemetry.HostContext host =
                            collectHostContext(
                                    a,
                                    site,
                                    video,
                                    ep,
                                    diag,
                                    surface,
                                    trackSelectionRecord,
                                    measuredFps,
                                    netSpeedBps,
                                    startUidRx >= 0L && curUidRx >= startUidRx
                                            ? (curUidRx - startUidRx)
                                            : -1L,
                                    staticDev,
                                    asyncMem);
                    MobilePlaybackTelemetry.Snapshot snap =
                            MobilePlaybackTelemetry.build(diag, host);
                    latestSnap[0] = snap;

                    titleTv.setText(snap.title.isEmpty() ? "播放媒体信息" : snap.title);
                    stateTv.setText(snap.engineBadge + " · " + snap.stateLabel + " · 实时参数");

                    renderBadges(a, badgeRow, snap.specBadges, p.accent, bindState);
                    renderTiles(a, tilesRow, snap.liveTiles, cardBgColor, bindState);
                    renderCards(a, cardsContainer, snap.cards, landscape, cardBgColor, bindState);

                    uiHandler.postDelayed(refreshTask[0], REFRESH_INTERVAL_MS);
                };

        dialog.setOnDismissListener(
                d -> {
                    uiHandler.removeCallbacks(refreshTask[0]);
                    if (onDismissExtra != null) onDismissExtra.run();
                });

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            DisplayMetrics dm = a.getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = w.getAttributes();
            if (landscape) {
                lp.width = Math.min(dm.widthPixels - a.dp(36), a.dp(740));
                lp.height = (int) (dm.heightPixels * 0.88f);
                lp.gravity = Gravity.CENTER;
            } else {
                lp.width = dm.widthPixels - a.dp(16);
                lp.height = (int) (dm.heightPixels * 0.82f);
                lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                lp.y = a.dp(8);
            }
            lp.dimAmount = 0.56f;
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setAttributes(lp);
        }

        dialog.show();
        refreshTask[0].run();
        return dialog;
    }

    private static final class StaticDeviceSnapshot {
        String deviceModel = "";
        String deviceSoC = "";
        String primaryAbi = "";
        String androidVersion = "";
        int sdkInt;
        int displayWidth;
        int displayHeight;
        float displayRefreshHz;
        boolean wideColorGamut;
        String supportedHdrTypes = "";
    }

    private static final class AsyncMemSnapshot {
        volatile long appPssBytes = -1L;
        volatile long systemAvailMemBytes = -1L;
        volatile long systemTotalMemBytes = -1L;
    }

    private static final class TileHolder {
        final TextView label;
        final TextView value;
        final TextView sub;

        TileHolder(TextView label, TextView value, TextView sub) {
            this.label = label;
            this.value = value;
            this.sub = sub;
        }
    }

    private static final class ViewBindState {
        String badgeSignature = "";
        final List<TileHolder> tileHolders = new ArrayList<>();
        String cardsLayoutSignature = "";
        final List<TextView> cardValueViews = new ArrayList<>();
    }

    private static StaticDeviceSnapshot collectStaticDeviceSnapshot(MainActivity a) {
        StaticDeviceSnapshot s = new StaticDeviceSnapshot();
        String manu = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        s.deviceModel =
                (!manu.isEmpty()
                                && !model.toLowerCase(Locale.ROOT)
                                        .startsWith(manu.toLowerCase(Locale.ROOT)))
                        ? (manu + " " + model)
                        : model;
        s.deviceSoC = Build.HARDWARE != null ? Build.HARDWARE : "";
        if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != null && !Build.SOC_MODEL.isEmpty()) {
            s.deviceSoC = Build.SOC_MODEL;
        }
        if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
            s.primaryAbi = Build.SUPPORTED_ABIS[0];
        }
        s.androidVersion = Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE;
        s.sdkInt = Build.VERSION.SDK_INT;
        try {
            WindowManager wm = (WindowManager) a.getSystemService(Context.WINDOW_SERVICE);
            Display disp = wm != null ? wm.getDefaultDisplay() : null;
            if (disp != null) {
                Display.Mode mode = disp.getMode();
                if (mode != null) {
                    s.displayWidth = mode.getPhysicalWidth();
                    s.displayHeight = mode.getPhysicalHeight();
                    s.displayRefreshHz = mode.getRefreshRate();
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    s.wideColorGamut = disp.isWideColorGamut();
                }
                if (Build.VERSION.SDK_INT >= 24) {
                    Display.HdrCapabilities caps = disp.getHdrCapabilities();
                    if (caps != null && caps.getSupportedHdrTypes() != null) {
                        List<String> hdrNames = new ArrayList<>();
                        for (int t : caps.getSupportedHdrTypes()) {
                            if (t == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
                                hdrNames.add("Dolby Vision");
                            else if (t == Display.HdrCapabilities.HDR_TYPE_HDR10)
                                hdrNames.add("HDR10");
                            else if (t == Display.HdrCapabilities.HDR_TYPE_HLG)
                                hdrNames.add("HLG");
                            else if (t == 4) hdrNames.add("HDR10+");
                        }
                        if (!hdrNames.isEmpty()) {
                            StringBuilder sb = new StringBuilder();
                            for (int i = 0; i < hdrNames.size(); i++) {
                                if (i > 0) sb.append(" / ");
                                sb.append(hdrNames.get(i));
                            }
                            s.supportedHdrTypes = sb.toString();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return s;
    }

    private static void sampleMemoryAsync(Context ctx, AsyncMemSnapshot out) {
        try {
            Debug.MemoryInfo mi = new Debug.MemoryInfo();
            Debug.getMemoryInfo(mi);
            out.appPssBytes = mi.getTotalPss() * 1024L;
        } catch (Throwable ignored) {
        }
        try {
            ActivityManager am =
                    (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo sysMem = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(sysMem);
                out.systemAvailMemBytes = sysMem.availMem;
                out.systemTotalMemBytes = sysMem.totalMem;
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isHlsStreamForAdSummary(String url, JSONObject diag) {
        if (url != null) {
            String low = url.toLowerCase(Locale.ROOT);
            if (low.contains(".m3u8")
                    || low.contains("/hls?")
                    || HlsStreamProxy.adStripStatsForLocalUrl(url) != null) {
                return true;
            }
        }
        if (diag != null) {
            String ff = diag.optString("file_format", "").toLowerCase(Locale.ROOT);
            String cm = diag.optString("container_mime", "").toLowerCase(Locale.ROOT);
            if (ff.contains("hls") || cm.contains("mpegurl")) return true;
        }
        return false;
    }

    private static MobilePlaybackTelemetry.HostContext collectHostContext(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode ep,
            JSONObject diag,
            VideoOutput surface,
            String trackSelectionRecord,
            double measuredFps,
            long netSpeedBps,
            long sessionRxBytes,
            StaticDeviceSnapshot staticDev,
            AsyncMemSnapshot asyncMem) {
        MobilePlaybackTelemetry.HostContext h = new MobilePlaybackTelemetry.HostContext();
        Cms.Episode activeEp = ep != null ? ep : a.activeEpisode;
        h.isLive = (site != null && "live".equals(site.key))
                || (activeEp != null
                        && activeEp.media != null
                        && activeEp.media.optBoolean("live"));
        h.mediaTitle = video != null && video.title != null ? video.title : "";
        StringBuilder sub = new StringBuilder();
        if (a.activeLine != null && a.activeLine.name != null && !a.activeLine.name.isEmpty()) {
            sub.append(a.activeLine.name);
        }
        if (activeEp != null && activeEp.name != null && !activeEp.name.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(activeEp.name);
        }
        h.mediaSubtitle = sub.toString();
        String diagUri = diag != null ? diag.optString("media_uri", "").trim() : "";
        h.streamUrl =
                !diagUri.isEmpty()
                        ? diagUri
                        : (activeEp != null && activeEp.url != null ? activeEp.url : "");
        if (surface != null) {
            h.surfaceIsSurfaceView = surface.usesSurfaceView();
            h.surfaceLabel = surface.outputName();
        }
        h.videoTrackSelection = trackSelectionRecord == null ? "" : trackSelectionRecord;
        if (a.prefs != null) {
            int picIdx = a.prefs.getInt(Prefs.PICTURE_EFFECT, 0);
            String[] picNames = {"标准", "鲜明", "影院", "护眼", "冷调"};
            h.pictureEffectLabel =
                    (picIdx >= 0 && picIdx < picNames.length) ? picNames[picIdx] : "标准";
            int audIdx = a.prefs.getInt(Prefs.AUDIO_EFFECT, 0);
            String[] audNames = {"关闭", "人声增强", "影院低音", "夜间模式", "清澈明亮"};
            h.audioEffectLabel =
                    (audIdx >= 0 && audIdx < audNames.length) ? audNames[audIdx] : "关闭";
            h.loudnessBoostDb = a.prefs.getInt(Prefs.LOUDNESS_BOOST, 0);
        }
        h.measuredRenderedFps = measuredFps;
        h.liveNetworkBytesPerSec = netSpeedBps;
        h.sessionNetworkBytes = sessionRxBytes;
        h.networkTransportLabel = detectNetworkTransport(a);

        // HLS auto ad-skip summary (only shown on VOD HLS streams)
        HlsStreamProxy.AdStripStats adStats =
                HlsStreamProxy.adStripStatsForLocalUrl(h.streamUrl);
        if (adStats != null && adStats.hasStrippedAds()) {
            h.adStripSummary = adStats.summaryText();
        } else if (!h.isLive
                && a.prefs != null
                && a.prefs.getBoolean(Prefs.HLS_AD_STRIP, false)
                && isHlsStreamForAdSummary(h.streamUrl, diag)) {
            h.adStripSummary = "已开启（当前流未检出插播广告）";
        }

        // Cached static Device, OS & Display parameters
        h.deviceModel = staticDev.deviceModel;
        h.deviceSoC = staticDev.deviceSoC;
        h.primaryAbi = staticDev.primaryAbi;
        h.androidVersion = staticDev.androidVersion;
        h.sdkInt = staticDev.sdkInt;
        h.displayWidth = staticDev.displayWidth;
        h.displayHeight = staticDev.displayHeight;
        h.displayRefreshHz = staticDev.displayRefreshHz;
        h.wideColorGamut = staticDev.wideColorGamut;
        h.supportedHdrTypes = staticDev.supportedHdrTypes;

        // Memory (PSS & system mem sampled off UI thread; Java heap is O(1))
        h.appPssBytes = asyncMem.appPssBytes;
        h.systemAvailMemBytes = asyncMem.systemAvailMemBytes;
        h.systemTotalMemBytes = asyncMem.systemTotalMemBytes;
        try {
            Runtime rt = Runtime.getRuntime();
            h.javaHeapUsedBytes = rt.totalMemory() - rt.freeMemory();
            h.javaHeapMaxBytes = rt.maxMemory();
        } catch (Throwable ignored) {
        }

        // Battery
        try {
            Intent batt = a.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt != null) {
                int lvl = batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = batt.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = batt.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                if (lvl >= 0 && scale > 0) {
                    h.batteryPercent = (lvl * 100) / scale;
                    h.batteryCharging =
                            status == BatteryManager.BATTERY_STATUS_CHARGING
                                    || status == BatteryManager.BATTERY_STATUS_FULL;
                }
            }
        } catch (Throwable ignored) {
        }

        return h;
    }

    private static String detectNetworkTransport(Context ctx) {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "";
            Network net = cm.getActiveNetwork();
            if (net == null) return "离线 / 无网络";
            NetworkCapabilities nc = cm.getNetworkCapabilities(net);
            if (nc == null) return "";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "以太网";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "蜂窝移动网络";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static long safeUidRxBytes() {
        try {
            long rx = TrafficStats.getUidRxBytes(Process.myUid());
            return rx == TrafficStats.UNSUPPORTED ? -1L : rx;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    private static boolean isLandscape(MainActivity a) {
        DisplayMetrics dm = a.getResources().getDisplayMetrics();
        return dm.widthPixels > dm.heightPixels;
    }

    private static TextView buildActionPill(MainActivity a, String text, int bg, int fg) {
        TextView tv = a.text(text, 12f, fg);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setPadding(a.dp(11), a.dp(6), a.dp(11), a.dp(6));
        tv.setBackground(a.bg(bg, 999f));
        return tv;
    }

    private static void renderBadges(
            MainActivity a,
            LinearLayout row,
            List<MobilePlaybackTelemetry.Badge> badges,
            int accent,
            ViewBindState state) {
        StringBuilder sig = new StringBuilder();
        for (MobilePlaybackTelemetry.Badge b : badges) {
            sig.append(b.label).append('#').append(b.accentTone).append('|');
        }
        String nextSig = sig.toString();
        if (nextSig.equals(state.badgeSignature)) return;
        state.badgeSignature = nextSig;
        row.removeAllViews();
        for (int i = 0; i < badges.size(); i++) {
            MobilePlaybackTelemetry.Badge b = badges.get(i);
            int bg;
            int stroke;
            int fg;
            switch (b.accentTone) {
                case 1:
                    bg = MobileTheme.withAlpha(accent, 0x33);
                    stroke = MobileTheme.withAlpha(accent, 0x99);
                    fg = 0xFFFFFFFF;
                    break;
                case 2:
                    bg = 0x389B51E0;
                    stroke = 0x88C084FC;
                    fg = 0xFFF3E8FF;
                    break;
                case 3:
                    bg = 0x3322C55E;
                    stroke = 0x804ADE80;
                    fg = 0xFFDCFCE7;
                    break;
                case 4:
                    bg = 0x3338BDF8;
                    stroke = 0x8038BDF8;
                    fg = 0xFFE0F2FE;
                    break;
                default:
                    bg = 0x22FFFFFF;
                    stroke = 0x38FFFFFF;
                    fg = 0xFFE2E8F0;
                    break;
            }
            TextView chip = a.text(b.label, 11f, fg);
            chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            chip.setPadding(a.dp(9), a.dp(4), a.dp(9), a.dp(4));
            GradientDrawable gd = a.bg(bg, 999f);
            gd.setStroke(MobileTheme.hairlinePx(a), stroke);
            chip.setBackground(gd);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = a.dp(6);
            row.addView(chip, lp);
        }
    }

    private static void renderTiles(
            MainActivity a,
            LinearLayout row,
            List<MobilePlaybackTelemetry.MetricTile> tiles,
            int cardBgColor,
            ViewBindState state) {
        if (state.tileHolders.size() == tiles.size() && !state.tileHolders.isEmpty()) {
            for (int i = 0; i < tiles.size(); i++) {
                MobilePlaybackTelemetry.MetricTile t = tiles.get(i);
                TileHolder h = state.tileHolders.get(i);
                if (!t.label.contentEquals(h.label.getText())) h.label.setText(t.label);
                if (!t.value.contentEquals(h.value.getText())) h.value.setText(t.value);
                if (t.sub.isEmpty()) {
                    h.sub.setVisibility(View.GONE);
                } else {
                    h.sub.setVisibility(View.VISIBLE);
                    if (!t.sub.contentEquals(h.sub.getText())) h.sub.setText(t.sub);
                }
            }
            return;
        }
        state.tileHolders.clear();
        row.removeAllViews();
        for (int i = 0; i < tiles.size(); i++) {
            MobilePlaybackTelemetry.MetricTile t = tiles.get(i);
            LinearLayout box = a.vertical();
            GradientDrawable bg = a.bg(cardBgColor, 12f);
            bg.setStroke(MobileTheme.hairlinePx(a), 0x1FFFFFFF);
            box.setBackground(bg);
            box.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));

            TextView lbl = a.text(t.label, 10.5f, 0xFF94A3B8);
            lbl.setSingleLine(true);
            box.addView(lbl);

            TextView val = a.text(t.value, 13.5f, 0xFFF8FAFC);
            val.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            val.setSingleLine(true);
            val.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(-1, -2);
            vLp.topMargin = a.dp(2);
            box.addView(val, vLp);

            TextView sub = a.text(t.sub, 10f, 0xFF7B8AA2);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setVisibility(t.sub.isEmpty() ? View.GONE : View.VISIBLE);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
            sLp.topMargin = a.dp(1);
            box.addView(sub, sLp);

            state.tileHolders.add(new TileHolder(lbl, val, sub));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = a.dp(6);
            row.addView(box, lp);
        }
    }

    private static void renderCards(
            MainActivity a,
            LinearLayout container,
            List<MobilePlaybackTelemetry.Card> cards,
            boolean landscape,
            int cardBgColor,
            ViewBindState state) {
        StringBuilder layoutSig = new StringBuilder(landscape ? "L:" : "P:");
        int totalRows = 0;
        for (MobilePlaybackTelemetry.Card c : cards) {
            layoutSig.append(c.id).append('[');
            for (MobilePlaybackTelemetry.Row r : c.rows) {
                layoutSig.append(r.label).append(',');
                totalRows++;
            }
            layoutSig.append("];");
        }
        String nextSig = layoutSig.toString();
        if (nextSig.equals(state.cardsLayoutSignature)
                && state.cardValueViews.size() == totalRows) {
            int idx = 0;
            for (MobilePlaybackTelemetry.Card c : cards) {
                for (MobilePlaybackTelemetry.Row r : c.rows) {
                    TextView vTv = state.cardValueViews.get(idx++);
                    if (!r.value.contentEquals(vTv.getText())) {
                        vTv.setText(r.value);
                    }
                }
            }
            return;
        }
        state.cardsLayoutSignature = nextSig;
        state.cardValueViews.clear();
        container.removeAllViews();
        if (!landscape) {
            for (int i = 0; i < cards.size(); i++) {
                View cardView = buildCardView(a, cards.get(i), cardBgColor, state.cardValueViews);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) lp.topMargin = a.dp(8);
                container.addView(cardView, lp);
            }
            return;
        }
        // Landscape: 2-column Bento grid
        for (int i = 0; i < cards.size(); i += 2) {
            LinearLayout pairRow = a.row();
            pairRow.setBaselineAligned(false);
            View left = buildCardView(a, cards.get(i), cardBgColor, state.cardValueViews);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, -2, 1f);
            pairRow.addView(left, lLp);

            if (i + 1 < cards.size()) {
                View right =
                        buildCardView(a, cards.get(i + 1), cardBgColor, state.cardValueViews);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, -2, 1f);
                rLp.leftMargin = a.dp(8);
                pairRow.addView(right, rLp);
            } else {
                // Full-width span for the 5th card in landscape
                left.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rowLp.topMargin = a.dp(8);
            container.addView(pairRow, rowLp);
        }
    }

    private static View buildCardView(
            MainActivity a,
            MobilePlaybackTelemetry.Card card,
            int cardBgColor,
            List<TextView> valueViewsOut) {
        LinearLayout box = a.vertical();
        GradientDrawable bg = a.bg(cardBgColor, 14f);
        bg.setStroke(MobileTheme.hairlinePx(a), 0x1FFFFFFF);
        box.setBackground(bg);
        box.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));

        TextView head = a.text(card.title, 12.5f, 0xFF93C5FD);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        box.addView(head);

        for (int i = 0; i < card.rows.size(); i++) {
            MobilePlaybackTelemetry.Row r = card.rows.get(i);
            LinearLayout line = a.row();
            line.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-1, -2);
            lLp.topMargin = a.dp(i == 0 ? 7 : 5);

            TextView kTv = a.text(r.label, 11.5f, 0xFF94A3B8);
            kTv.setMinWidth(a.dp(86));
            line.addView(kTv, new LinearLayout.LayoutParams(a.dp(92), -2));

            TextView vTv = a.text(r.value, 11.5f, 0xFFF1F5F9);
            vTv.setGravity(Gravity.END);
            line.addView(vTv, new LinearLayout.LayoutParams(0, -2, 1f));
            valueViewsOut.add(vTv);
            box.addView(line, lLp);
        }
        return box;
    }
}
