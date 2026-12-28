package com.pilipala.marcomovie;

import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Lazy on-demand Official Web Live Source player ({@code MobileWebLivePlayer}).
 *
 * <p>Designed for official broadcast HTML5/MSE ({@code blob:}) web live channels ({@code
 * webview://}, {@code web://}, {@code #webview}, {@code playerType=webview}, or {@code .html} web
 * live pages in M3U/TXT/JSON playlists):
 * <ul>
 *   <li><b>Zero Startup Bloat</b>: Allocates 0 RAM, 0 threads, and 0 WebView instances unless the
 *       user explicitly opens a web live channel; tears down &amp; destroys the WebView off-frame
 *       on exit so 0 MB lingers.
 *   <li><b>MSE &amp; Direct {@code <video>} Cinema Isolation</b>: Desktop broadcast User-Agent +
 *       {@code mediaPlaybackRequiresUserGesture=false} + DOM {@code <video>} fullscreen isolation
 *       &amp; stall-recovery JS so official MSE {@code blob:} streams play full-bleed without web
 *       banners or 30s sniffer timeouts.
 *   <li><b>Optional Native Hardware Upgrade</b>: Passively detects any non-blob direct {@code
 *       .m3u8} / {@code .flv} stream and surfaces a 1-tap {@code 原生硬解} upgrade pill while keeping
 *       official web playback uninterrupted.
 *   <li><b>Instant (&lt; 3ms) Top-Left Back</b>: Detaches WebView immediately on frame 0 and
 *       destroys asynchronously after screen return.
 * </ul>
 */
final class MobileWebLivePlayer {
    static final String DESKTOP_BROADCAST_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    private static final Pattern DIRECT_STREAM_EXT =
            Pattern.compile(
                    "(?i).*\\.(m3u8|m3u|flv|ts|m2ts|mpd|mp4|mkv|webm|mov|avi|aac|mp3|m4a)([?&#].*)?$");
    private static final Pattern HTML_LIVE_PAGE_EXT =
            Pattern.compile("(?i)^https?://[^\\s]+\\.(?:s?html?|php|aspx?|jsp)([?#].*)?$");

    private static Session activeSession;

    private MobileWebLivePlayer() {}

    // =========================================================================
    // 1. Pure-JVM Web Live URL Classifier, Unwrapper & Isolation JS Builder
    // =========================================================================

    static boolean isWebLiveScheme(String rawUrl) {
        if (rawUrl == null) return false;
        String u = rawUrl.trim();
        return u.regionMatches(true, 0, "webview://", 0, 10)
                || u.regionMatches(true, 0, "web://", 0, 6)
                || u.regionMatches(true, 0, "wv://", 0, 5);
    }

    static boolean isWebLiveOptionMap(Map<String, String> opts) {
        if (opts == null || opts.isEmpty()) return false;
        for (Map.Entry<String, String> e : opts.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            String k = e.getKey().trim().toLowerCase(Locale.ROOT);
            String v = e.getValue().trim().toLowerCase(Locale.ROOT);
            if (("playertype".equals(k)
                            || "player_type".equals(k)
                            || "type".equals(k)
                            || "parse".equals(k))
                    && ("webview".equals(v) || "web".equals(v) || "h5".equals(v))) {
                return true;
            }
            if ("webview".equals(k) && ("1".equals(v) || "true".equals(v) || "yes".equals(v))) {
                return true;
            }
        }
        return false;
    }

    static boolean isWebLiveStream(
            String rawUrl, Map<String, String> streamOptions, Map<String, String> channelOptions) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        String u = rawUrl.trim();
        if (isWebLiveScheme(u)) return true;
        if (LiveQualityPolicy.isMulticastUrl(u) || LiveQualityPolicy.isEmbyLiveUrl(u)) {
            return false;
        }
        if (isWebLiveOptionMap(streamOptions) || isWebLiveOptionMap(channelOptions)) {
            return Cms.isHttp(unwrapTargetHttpUrl(u));
        }
        if (!Cms.isHttp(u)) return false;
        String lower = u.toLowerCase(Locale.ROOT);
        if (lower.endsWith("#webview")
                || lower.contains("#webview&")
                || lower.contains("?webview=1")) {
            return true;
        }
        if (DIRECT_STREAM_EXT.matcher(u).matches()) return false;
        if (lower.contains("/udp/")
                || lower.contains("/rtp/")
                || lower.contains("127.0.0.1")
                || lower.contains("localhost")
                || lower.contains(".m3u8")
                || lower.contains(".flv")
                || lower.contains("plTV/8888")) {
            return false;
        }
        return HTML_LIVE_PAGE_EXT.matcher(u).matches();
    }

    static boolean isWebLiveStream(LiveCatalog.Channel channel, LiveCatalog.Stream stream) {
        if (stream == null) return false;
        return isWebLiveStream(
                stream.url, stream.options, channel != null ? channel.options : null);
    }

    /**
     * Unwraps {@code webview://https://…/live}, {@code webview://host/path}, {@code web://…/live},
     * and {@code #webview} markers into a clean {@code http(s)://} page URL.
     */
    static String unwrapTargetHttpUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String u = rawUrl.trim();
        if (u.isEmpty()) return "";
        if (u.regionMatches(true, 0, "webview://", 0, 10)) {
            u = u.substring(10).trim();
        } else if (u.regionMatches(true, 0, "web://", 0, 6)) {
            u = u.substring(6).trim();
        } else if (u.regionMatches(true, 0, "wv://", 0, 5)) {
            u = u.substring(5).trim();
        }
        int hash = u.indexOf('#');
        if (hash >= 0) {
            String frag = u.substring(hash + 1).trim().toLowerCase(Locale.ROOT);
            if ("webview".equals(frag) || frag.startsWith("webview&")) {
                u = u.substring(0, hash).trim();
            }
        }
        if (u.isEmpty()) return "";
        if (u.startsWith("//")) {
            u = "https:" + u;
        } else if (!u.regionMatches(true, 0, "http://", 0, 7)
                && !u.regionMatches(true, 0, "https://", 0, 8)
                && !u.contains("://")
                && u.indexOf('.') > 0) {
            u = "https://" + u;
        }
        return Cms.isHttp(u) ? u : "";
    }

    static String resolveEffectiveUserAgent(Map<String, String> headers) {
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if ("User-Agent".equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                    String ua = e.getValue().trim();
                    if (!ua.isEmpty()
                            && !ua.equals(Cms.USER_AGENT)
                            && !ua.toLowerCase(Locale.ROOT).startsWith("okhttp/")
                            && !ua.toLowerCase(Locale.ROOT).startsWith("lavf/")) {
                        return ua;
                    }
                }
            }
        }
        return DESKTOP_BROADCAST_UA;
    }

    /**
     * Builds the idempotent DOM {@code <video>} Cinema Isolation &amp; Autoplay script injected
     * into official web live pages. Supports HTML5 MSE ({@code blob:}) players and accessible
     * same-origin {@code <iframe>} players.
     */
    static String buildCinemaVideoIsolationJs(boolean requestUnmute, boolean interactiveMode) {
        String pointerRule = interactiveMode ? "auto" : "none";
        return "(function(){try{"
                + "var d=document;"
                + "var st=d.getElementById('__mm_weblive_style');"
                + "if(!st){st=d.createElement('style');st.id='__mm_weblive_style';d.head.appendChild(st);}"
                + "st.textContent='html,body{background:#000!important;margin:0!important;padding:0!important;overflow:hidden!important;width:100vw!important;height:100vh!important;}'"
                + "+'video.__mm_primary_live{position:fixed!important;inset:0!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;max-width:100vw!important;max-height:100vh!important;object-fit:contain!important;background:#000!important;z-index:2147483646!important;transform:none!important;pointer-events:"
                + pointerRule
                + "!important;}';"
                + "function collectVideos(doc,out){if(!doc)return;try{var vs=doc.getElementsByTagName('video');for(var i=0;i<vs.length;i++)out.push(vs[i]);"
                + "var ifs=doc.getElementsByTagName('iframe');for(var j=0;j<ifs.length;j++){try{if(ifs[j].contentDocument)collectVideos(ifs[j].contentDocument,out);}catch(e){}}}catch(e){}}"
                + "var list=[];collectVideos(d,list);"
                + "if(!list.length){"
                + "var btns=d.querySelectorAll('.vjs-big-play-button,.prism-big-play-btn,.xgplayer-start,.dplayer-play-icon,[class*=\"play-btn\"],[class*=\"play_btn\"]');"
                + "for(var b=0;b<btns.length;b++){try{btns[b].click();}catch(e){}}"
                + "return 'NO_VIDEO';}"
                + "var best=list[0],bestScore=-1;"
                + "for(var k=0;k<list.length;k++){var v=list[k];var r=v.getBoundingClientRect();"
                + "var sc=(r.width*r.height)+(v.readyState>0?500000:0)+((v.currentSrc||v.src)?250000:0);"
                + "if(sc>bestScore){bestScore=sc;best=v;}}"
                + "for(var m=0;m<list.length;m++){if(list[m]!==best){list[m].classList.remove('__mm_primary_live');try{list[m].pause();}catch(e){}}}"
                + "best.classList.add('__mm_primary_live');"
                + "best.setAttribute('playsinline','true');best.setAttribute('webkit-playsinline','true');"
                + "best.controls="
                + (interactiveMode ? "true" : "false")
                + ";"
                + "var anc=best.parentElement;while(anc&&anc!==d.body&&anc!==d.documentElement){"
                + "try{anc.style.setProperty('z-index','2147483645','important');anc.style.setProperty('overflow','visible','important');anc.style.setProperty('transform','none','important');}catch(e){}anc=anc.parentElement;}"
                + "if("
                + (requestUnmute ? "true" : "false")
                + "){best.muted=false;if(best.volume<0.2)best.volume=1.0;}"
                + "if(best.paused){var p=best.play();if(p&&p.catch){p.catch(function(){best.muted=true;best.play();if(window.MarcoWebLive)window.MarcoWebLive.onMutedAutoplay();});}}"
                + "if(!best.__mmBound){best.__mmBound=true;"
                + "best.addEventListener('playing',function(){if(window.MarcoWebLive)window.MarcoWebLive.onVideoPlaying(best.videoWidth||0,best.videoHeight||0,!!best.muted);});"
                + "best.addEventListener('waiting',function(){if(window.MarcoWebLive)window.MarcoWebLive.onVideoBuffering();});}"
                + "if(best.readyState>=2&&!best.paused&&window.MarcoWebLive){window.MarcoWebLive.onVideoPlaying(best.videoWidth||0,best.videoHeight||0,!!best.muted);}"
                + "return best.paused?'PAUSED':'PLAYING';"
                + "}catch(err){return 'ERR';}})();";
    }

    // =========================================================================
    // 2. Full-Screen Hardware WebView Cinema Session Lifecycle
    // =========================================================================

    static boolean isActive() {
        return activeSession != null && !activeSession.closed;
    }

    static boolean closeActive(MainActivity a) {
        Session s = activeSession;
        if (s == null) return false;
        activeSession = null;
        s.teardownFast();
        return true;
    }

    static void open(
            final MainActivity a,
            final LiveCatalog.Source source,
            final LiveCatalog.Channel channel,
            final LiveCatalog.Stream stream) {
        if (a == null || a.isFinishing() || channel == null || stream == null) return;
        final String pageUrl = unwrapTargetHttpUrl(stream.url);
        if (pageUrl.isEmpty()) {
            a.toast("网页直播源地址无效");
            return;
        }
        MobileFloatingMiniPlayer.closeIfActive(a, true);
        closeActive(a);
        if (a.player != null) {
            a.releasePlayer();
        }
        MainActivity.Screen screen =
                new MainActivity.Screen(
                        () -> {
                            closeActive(a);
                            Session session = new Session(a, source, channel, stream, pageUrl);
                            activeSession = session;
                            session.mount();
                        });
        screen.player = true;
        if (a.current != null && a.current.player) {
            a.current = screen;
            screen.render.run();
        } else {
            a.open(screen, true);
        }
    }

    private static final class Session {
        final MainActivity a;
        final LiveCatalog.Source source;
        final LiveCatalog.Channel channel;
        final LiveCatalog.Stream stream;
        final String pageUrl;
        final Map<String, String> requestHeaders = new LinkedHashMap<>();

        FrameLayout stageRoot;
        FrameLayout webContainer;
        WebView webView;
        View customFullscreenView;
        WebChromeClient.CustomViewCallback customViewCallback;

        LinearLayout topHudBar;
        LinearLayout loadingPill;
        TextView loadingText;
        TextView unmutePill;
        TextView nativeUpgradePill;
        TextView interactTogglePill;
        TextView interactiveExitPill;

        boolean closed;
        boolean hudVisible = true;
        boolean interactiveWebMode = false;
        boolean userRequestedUnmute = true;
        boolean videoPlayingObserved = false;
        volatile String sniffedDirectStreamUrl = "";
        final Map<String, String> sniffedDirectHeaders = new LinkedHashMap<>();

        private final Runnable hideHudTask =
                () -> {
                    if (!closed && hudVisible && videoPlayingObserved && !interactiveWebMode) {
                        setHudVisible(false);
                    }
                };

        private final Runnable isolationHeartbeatTask =
                new Runnable() {
                    @Override
                    public void run() {
                        if (closed || a.isFinishing() || webView == null) return;
                        injectIsolationJs();
                        a.ui.postDelayed(this, videoPlayingObserved ? 2200L : 850L);
                    }
                };

        Session(
                MainActivity a,
                LiveCatalog.Source source,
                LiveCatalog.Channel channel,
                LiveCatalog.Stream stream,
                String pageUrl) {
            this.a = a;
            this.source = source;
            this.channel = channel;
            this.stream = stream;
            this.pageUrl = pageUrl;
            if (stream.headers != null) {
                this.requestHeaders.putAll(stream.headers);
            }
        }

        void mount() {
            a.applyMobileSystemBars(true);
            a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            if (a.getWindow() != null) {
                a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }

            stageRoot = new FrameLayout(a);
            stageRoot.setTag("mobile-web-live-stage");
            stageRoot.setBackgroundColor(Color.BLACK);

            webContainer = new FrameLayout(a);
            webContainer.setBackgroundColor(Color.BLACK);
            stageRoot.addView(webContainer, new FrameLayout.LayoutParams(-1, -1));

            // Touch shield in TV immersion mode so single-tap toggles clean HUD instead of clicking
            // stray web links; disabled when user toggles "网页触控".
            final View touchInterceptor = new View(a);
            touchInterceptor.setBackgroundColor(Color.TRANSPARENT);
            touchInterceptor.setOnTouchListener(
                    (v, ev) -> {
                        if (interactiveWebMode) return false;
                        if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                            setHudVisible(!hudVisible);
                        }
                        return true;
                    });
            stageRoot.addView(touchInterceptor, new FrameLayout.LayoutParams(-1, -1));

            buildHudOverlay();

            a.root = stageRoot;
            a.setContentView(stageRoot);
            a.watchRootLayout(stageRoot);

            initAndLoadWebView();
            scheduleHudAutoHide();
        }

        private void buildHudOverlay() {
            MobileTheme.Palette p = MobileTheme.of(a);

            // Center loading capsule
            loadingPill = a.row();
            loadingPill.setGravity(Gravity.CENTER_VERTICAL);
            loadingPill.setPadding(a.dp(16), a.dp(10), a.dp(18), a.dp(10));
            GradientDrawable lBg = a.bg(0xD8111520, 999);
            lBg.setStroke(MobileTheme.hairlinePx(a), 0x33FFFFFF);
            loadingPill.setBackground(lBg);
            loadingText = a.text("正在连接官方网页直播：" + channel.name + " …", 13f, Color.WHITE);
            loadingText.setSingleLine(true);
            loadingText.setEllipsize(TextUtils.TruncateAt.END);
            loadingPill.addView(loadingText);
            stageRoot.addView(loadingPill, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

            // Unmute prompt capsule (shown only if browser policy forced muted autoplay)
            unmutePill = a.text("点击开启直播声音", 13f, Color.WHITE);
            unmutePill.setTypeface(null, Typeface.BOLD);
            unmutePill.setPadding(a.dp(16), a.dp(9), a.dp(16), a.dp(9));
            unmutePill.setBackground(MobileTheme.accentPillBg(a, 999));
            unmutePill.setVisibility(View.GONE);
            MobileMotion.bindPress(unmutePill, 0.94f);
            unmutePill.setOnClickListener(
                    v -> {
                        userRequestedUnmute = true;
                        unmutePill.setVisibility(View.GONE);
                        if (webView != null && Build.VERSION.SDK_INT >= 19) {
                            webView.evaluateJavascript(
                                    "(function(){var vs=document.querySelectorAll('video');"
                                            + "for(var i=0;i<vs.length;i++){vs[i].muted=false;vs[i].volume=1.0;vs[i].play();}})();",
                                    null);
                        }
                    });
            FrameLayout.LayoutParams umLp =
                    new FrameLayout.LayoutParams(
                            -2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            umLp.bottomMargin = a.dp(28);
            stageRoot.addView(unmutePill, umLp);

            // Corner pill to exit interactive web touch mode
            interactiveExitPill = a.text("完成网页操作 · 返回沉浸模式", 12f, Color.WHITE);
            interactiveExitPill.setTypeface(null, Typeface.BOLD);
            interactiveExitPill.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
            GradientDrawable exitBg = a.bg(0xE0141824, 999);
            exitBg.setStroke(a.dp(1), p.accent);
            interactiveExitPill.setBackground(exitBg);
            interactiveExitPill.setVisibility(View.GONE);
            MobileMotion.bindPress(interactiveExitPill, 0.94f);
            interactiveExitPill.setOnClickListener(v -> setInteractiveWebMode(false));
            FrameLayout.LayoutParams exLp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            exLp.topMargin = Math.max(a.statusBarHeight(), a.dp(14)) + a.dp(6);
            exLp.rightMargin = a.dp(18);
            stageRoot.addView(interactiveExitPill, exLp);

            // Top Smoked-Glass Cinema Bar
            topHudBar = a.row();
            topHudBar.setTag("web-live-top-hud");
            topHudBar.setGravity(Gravity.CENTER_VERTICAL);
            int topPad = Math.max(a.statusBarHeight(), a.dp(12)) + a.dp(6);
            topHudBar.setPadding(a.dp(16), topPad, a.dp(16), a.dp(14));
            topHudBar.setBackground(
                    new GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[] {0xD8080A10, 0x88080A10, Color.TRANSPARENT}));

            FrameLayout backBtn = new FrameLayout(a);
            backBtn.setTag("web-live-back");
            backBtn.setContentDescription("返回");
            GradientDrawable backBg = a.bg(0x52141822, 999);
            backBg.setStroke(MobileTheme.hairlinePx(a), 0x38FFFFFF);
            backBtn.setBackground(backBg);
            MobileIcons.IconView backIc =
                    MobileIcons.create(a, MobileIcons.IC_BACK, 19f, Color.WHITE);
            backIc.setStrokeWidthUnits(2.2f);
            backBtn.addView(
                    backIc, new FrameLayout.LayoutParams(a.dp(19), a.dp(19), Gravity.CENTER));
            MobileMotion.bindPress(backBtn, 0.92f);
            backBtn.setOnClickListener(v -> navigateBackInstant());
            topHudBar.addView(backBtn, new LinearLayout.LayoutParams(a.dp(38), a.dp(38)));

            LinearLayout titleCol = a.vertical();
            LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, -2, 1f);
            tcLp.leftMargin = a.dp(12);
            tcLp.rightMargin = a.dp(10);
            TextView titleTv = a.text(channel.name, 15.5f, Color.WHITE);
            titleTv.setTypeface(null, Typeface.BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleCol.addView(titleTv);

            String lineName =
                    stream.label != null && !stream.label.trim().isEmpty()
                            ? stream.label.trim()
                            : "官方网页稳定源";
            TextView subTv = a.text(lineName + " · 网页硬件直出", 11.5f, 0xCCCBD5E1);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            titleCol.addView(subTv);
            topHudBar.addView(titleCol, tcLp);

            // Optional 1-tap upgrade to native Exo/MPV when direct m3u8/flv is sniffed
            nativeUpgradePill = buildHudChip("原生硬解", p.accent, true);
            nativeUpgradePill.setVisibility(View.GONE);
            nativeUpgradePill.setOnClickListener(v -> upgradeToNativePlayer());
            addHudChip(topHudBar, nativeUpgradePill);

            if (a.liveSession != null
                    && a.liveSession.channels != null
                    && a.liveSession.channels.size() > 1) {
                TextView prevChBtn = buildHudChip("上一台", Color.WHITE, false);
                prevChBtn.setOnClickListener(v -> stepChannel(-1));
                addHudChip(topHudBar, prevChBtn);

                TextView nextChBtn = buildHudChip("下一台", Color.WHITE, false);
                nextChBtn.setOnClickListener(v -> stepChannel(1));
                addHudChip(topHudBar, nextChBtn);
            }

            if (channel.streams != null && channel.streams.size() > 1) {
                int idx = Math.max(0, channel.streams.indexOf(stream));
                TextView lineChip =
                        buildHudChip(
                                "线路 " + (idx + 1) + "/" + channel.streams.size(),
                                Color.WHITE,
                                false);
                lineChip.setOnClickListener(v -> showLineSwitcher());
                addHudChip(topHudBar, lineChip);
            }

            interactTogglePill = buildHudChip("网页触控", Color.WHITE, false);
            interactTogglePill.setOnClickListener(v -> setInteractiveWebMode(true));
            addHudChip(topHudBar, interactTogglePill);

            TextView reloadChip = buildHudChip("刷新", Color.WHITE, false);
            reloadChip.setOnClickListener(
                    v -> {
                        if (webView != null) {
                            videoPlayingObserved = false;
                            loadingPill.setVisibility(View.VISIBLE);
                            loadingText.setText("正在重新加载网页直播…");
                            webView.reload();
                        }
                        scheduleHudAutoHide();
                    });
            addHudChip(topHudBar, reloadChip);

            stageRoot.addView(topHudBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        }

        private TextView buildHudChip(String label, int inkColor, boolean accentFill) {
            TextView tv = a.text(label, 12f, accentFill ? Color.WHITE : inkColor);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(a.dp(11), a.dp(6.5f), a.dp(11), a.dp(6.5f));
            if (accentFill) {
                tv.setBackground(MobileTheme.accentPillBg(a, 999));
            } else {
                GradientDrawable bg = a.bg(0x52141822, 999);
                bg.setStroke(MobileTheme.hairlinePx(a), 0x36FFFFFF);
                tv.setBackground(bg);
            }
            MobileMotion.bindPress(tv, 0.93f);
            return tv;
        }

        private void addHudChip(LinearLayout row, View chip) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = a.dp(7);
            row.addView(chip, lp);
        }

        private void setInteractiveWebMode(boolean enabled) {
            interactiveWebMode = enabled;
            if (enabled) {
                setHudVisible(false);
                interactiveExitPill.setVisibility(View.VISIBLE);
                a.toast("已开启网页触控，可直接点击网页内清晰度或播放控件");
            } else {
                interactiveExitPill.setVisibility(View.GONE);
                setHudVisible(true);
            }
            injectIsolationJs();
        }

        private void setHudVisible(boolean visible) {
            hudVisible = visible;
            a.ui.removeCallbacks(hideHudTask);
            if (topHudBar != null) {
                topHudBar.setVisibility(visible ? View.VISIBLE : View.GONE);
            }
            if (visible) {
                scheduleHudAutoHide();
            }
        }

        private void scheduleHudAutoHide() {
            a.ui.removeCallbacks(hideHudTask);
            a.ui.postDelayed(hideHudTask, 4200L);
        }

        @android.annotation.SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
        private void initAndLoadWebView() {
            Cms.Config cfg = a.config;
            final List<String> adHosts = cfg != null ? cfg.ads : Collections.<String>emptyList();
            final List<Cms.SniffRule> sniffRules =
                    cfg != null ? cfg.rules : Collections.<Cms.SniffRule>emptyList();

            WebView wv = null;
            try {
                wv = new WebView(a);
                wv.setBackgroundColor(Color.BLACK);
                wv.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                WebSettings ws = wv.getSettings();
                ws.setJavaScriptEnabled(true);
                ws.setDomStorageEnabled(true);
                ws.setDatabaseEnabled(true);
                ws.setLoadWithOverviewMode(true);
                ws.setUseWideViewPort(true);
                ws.setAllowFileAccess(false);
                ws.setAllowContentAccess(false);
                ws.setSupportZoom(false);
                ws.setBuiltInZoomControls(false);
                ws.setDisplayZoomControls(false);
                ws.setMediaPlaybackRequiresUserGesture(false);
                if (Build.VERSION.SDK_INT >= 21) {
                    ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
                }
                ws.setUserAgentString(resolveEffectiveUserAgent(requestHeaders));

                try {
                    CookieManager cm = CookieManager.getInstance();
                    cm.setAcceptCookie(true);
                    if (Build.VERSION.SDK_INT >= 21) {
                        cm.setAcceptThirdPartyCookies(wv, true);
                    }
                    for (Map.Entry<String, String> h : requestHeaders.entrySet()) {
                        if ("Cookie".equalsIgnoreCase(h.getKey()) && h.getValue() != null) {
                            for (String part : h.getValue().split(";")) {
                                String c = part.trim();
                                if (!c.isEmpty()) cm.setCookie(pageUrl, c);
                            }
                            if (Build.VERSION.SDK_INT >= 21) cm.flush();
                        }
                    }
                } catch (Throwable ignored) {
                }

                wv.addJavascriptInterface(new JsBridge(), "MarcoWebLive");
                wv.setWebChromeClient(
                        new WebChromeClient() {
                            @Override
                            public void onShowCustomView(View view, CustomViewCallback callback) {
                                if (closed) {
                                    if (callback != null) callback.onCustomViewHidden();
                                    return;
                                }
                                if (customFullscreenView != null && callback != null) {
                                    callback.onCustomViewHidden();
                                    return;
                                }
                                customFullscreenView = view;
                                customViewCallback = callback;
                                webContainer.addView(view, new FrameLayout.LayoutParams(-1, -1));
                                loadingPill.setVisibility(View.GONE);
                            }

                            @Override
                            public void onHideCustomView() {
                                if (customFullscreenView != null) {
                                    webContainer.removeView(customFullscreenView);
                                    customFullscreenView = null;
                                }
                                if (customViewCallback != null) {
                                    try {
                                        customViewCallback.onCustomViewHidden();
                                    } catch (Throwable ignored) {
                                    }
                                    customViewCallback = null;
                                }
                            }
                        });

                wv.setWebViewClient(
                        new WebViewClient() {
                            @Override
                            public WebResourceResponse shouldInterceptRequest(
                                    WebView view, WebResourceRequest request) {
                                String u =
                                        request != null && request.getUrl() != null
                                                ? request.getUrl().toString()
                                                : "";
                                if (!u.isEmpty()) {
                                    if (WebResolver.isBlockedAdUrl(u, adHosts)) {
                                        return new WebResourceResponse(
                                                "text/plain",
                                                "utf-8",
                                                new ByteArrayInputStream(new byte[0]));
                                    }
                                    if (sniffedDirectStreamUrl.isEmpty()
                                            && !u.startsWith("blob:")
                                            && WebResolver.isMedia(u, pageUrl, sniffRules)) {
                                        onDirectStreamSniffed(u, request.getRequestHeaders());
                                    }
                                }
                                return null;
                            }

                            @Override
                            public boolean shouldOverrideUrlLoading(
                                    WebView view, WebResourceRequest request) {
                                String u =
                                        request != null && request.getUrl() != null
                                                ? request.getUrl().toString()
                                                : "";
                                return !Cms.isHttp(u);
                            }

                            @Override
                            public void onPageFinished(WebView view, String url) {
                                if (closed) return;
                                injectIsolationJs();
                            }

                            @Override
                            public boolean onRenderProcessGone(
                                    WebView view, RenderProcessGoneDetail detail) {
                                if (!closed) {
                                    a.ui.post(
                                            () -> {
                                                if (!closed) {
                                                    a.toast("网页直播渲染进程已重置，正在自动恢复…");
                                                    navigateBackInstant();
                                                }
                                            });
                                }
                                return true;
                            }
                        });
            } catch (Throwable err) {
                AppLog.w("MobileWebLivePlayer", "WebView unavailable", err);
                if (wv != null) {
                    try {
                        wv.destroy();
                    } catch (Throwable ignored) {
                    }
                }
                a.toast("当前系统缺少 WebView 组件，无法打开网页直播源");
                navigateBackInstant();
                return;
            }

            this.webView = wv;
            webContainer.addView(wv, new FrameLayout.LayoutParams(-1, -1));
            if (requestHeaders.isEmpty()) {
                wv.loadUrl(pageUrl);
            } else {
                wv.loadUrl(pageUrl, requestHeaders);
            }
            a.ui.postDelayed(isolationHeartbeatTask, 700L);
        }

        private void injectIsolationJs() {
            if (closed || webView == null || Build.VERSION.SDK_INT < 19) return;
            try {
                webView.evaluateJavascript(
                        buildCinemaVideoIsolationJs(userRequestedUnmute, interactiveWebMode), null);
            } catch (Throwable ignored) {
            }
        }

        private void onDirectStreamSniffed(String mediaUrl, Map<String, String> reqHeaders) {
            if (closed || mediaUrl == null || mediaUrl.isEmpty()) return;
            sniffedDirectStreamUrl = mediaUrl;
            synchronized (sniffedDirectHeaders) {
                sniffedDirectHeaders.clear();
                sniffedDirectHeaders.putAll(requestHeaders);
                if (reqHeaders != null) {
                    sniffedDirectHeaders.putAll(reqHeaders);
                }
                if (!sniffedDirectHeaders.containsKey("Referer")) {
                    sniffedDirectHeaders.put("Referer", pageUrl);
                }
            }
            a.ui.post(
                    () -> {
                        if (!closed && nativeUpgradePill != null) {
                            nativeUpgradePill.setVisibility(View.VISIBLE);
                        }
                    });
        }

        private void upgradeToNativePlayer() {
            String direct = sniffedDirectStreamUrl;
            if (direct == null || direct.isEmpty()) return;
            Map<String, String> hs = new LinkedHashMap<>();
            synchronized (sniffedDirectHeaders) {
                hs.putAll(sniffedDirectHeaders);
            }
            try {
                String cookie = CookieManager.getInstance().getCookie(direct);
                if ((cookie == null || cookie.isEmpty())) {
                    cookie = CookieManager.getInstance().getCookie(pageUrl);
                }
                if (cookie != null && !cookie.isEmpty() && !hs.containsKey("Cookie")) {
                    hs.put("Cookie", cookie);
                }
            } catch (Throwable ignored) {
            }
            if (activeSession == this) {
                activeSession = null;
            }
            teardownFast();
            Cms.Site liveSite = new Cms.Site();
            liveSite.key = "live";
            liveSite.name = source != null ? source.name : "直播";
            liveSite.api = direct;
            liveSite.type = 1;
            liveSite.headers.putAll(hs);
            Cms.Video v = new Cms.Video();
            v.title = channel.name;
            Cms.Episode ep = new Cms.Episode();
            ep.name = stream.label != null && !stream.label.isEmpty() ? stream.label : "网页直连";
            ep.url = direct;
            ep.headers.putAll(hs);
            try {
                ep.media.put("live", true);
            } catch (Exception ignored) {
            }
            LiveController.openLivePlayerScreen(a, liveSite, v, ep);
        }

        private void stepChannel(int delta) {
            if (a.liveSession == null
                    || a.liveSession.channels == null
                    || a.liveSession.channels.isEmpty()) {
                return;
            }
            int total = a.liveSession.channels.size();
            int nextIdx = ((a.liveSession.index + delta) % total + total) % total;
            a.liveSession.index = nextIdx;
            LiveCatalog.Channel nextCh = a.liveSession.channels.get(nextIdx);
            if (nextCh == null || nextCh.streams.isEmpty()) return;
            if (activeSession == this) activeSession = null;
            teardownFast();
            LiveController.playLive(a, a.liveSession.source, nextCh, nextCh.streams.get(0));
        }

        private void showLineSwitcher() {
            if (channel.streams == null || channel.streams.size() <= 1) return;
            String[] labels = LiveController.streamLabelsFor(a, channel);
            int curIdx = Math.max(0, channel.streams.indexOf(stream));
            MobileBottomSheet.showPicker(
                    a,
                    channel.name + " · 切换直播线路",
                    "支持官方网页稳定源与常规直播流无缝互切",
                    labels,
                    curIdx,
                    idx -> {
                        if (idx < 0 || idx >= channel.streams.size()) return;
                        LiveCatalog.Stream picked = channel.streams.get(idx);
                        if (picked == stream) return;
                        if (activeSession == this) activeSession = null;
                        teardownFast();
                        LiveController.playLive(
                                a,
                                source != null
                                        ? source
                                        : (a.liveSession != null
                                                ? a.liveSession.source
                                                : new LiveCatalog.Source()),
                                channel,
                                picked);
                    });
        }

        void navigateBackInstant() {
            if (activeSession == this) {
                activeSession = null;
            }
            teardownFast();
            a.applyMobileSystemBars(false);
            float swDp = 360f;
            try {
                float d = Math.max(1f, a.getResources().getDisplayMetrics().density);
                swDp = Math.min(a.windowWidth(), a.windowHeight()) / d;
            } catch (Throwable ignored) {
            }
            boolean restorePortrait = swDp < 600f;
            a.setRequestedOrientation(
                    restorePortrait
                            ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            : ActivityInfo.SCREEN_ORIENTATION_USER);
            if (restorePortrait && a.usableWidth > a.usableHeight && a.usableHeight > 0) {
                int tmp = a.usableWidth;
                a.usableWidth = a.usableHeight;
                a.usableHeight = tmp;
            }
            if (restorePortrait) {
                a.ui.postDelayed(
                        () -> {
                            if (!a.isFinishing() && (a.current == null || !a.current.player)) {
                                a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER);
                            }
                        },
                        420L);
            }
            if (!a.back.isEmpty()) {
                a.generation++;
                a.current = a.back.pop();
                a.renderReturn(a.current);
                a.restore(a.current);
            } else {
                MobileRootShell.openTab(a, MobileRootShell.TAB_LIVE);
            }
        }

        /**
         * Sub-millisecond synchronous detach + deferred WebView destruction so clicking top-left
         * Back responds on the immediate next frame (&lt; 3ms) with zero WebView memory residue.
         */
        void teardownFast() {
            if (closed) return;
            closed = true;
            a.ui.removeCallbacks(hideHudTask);
            a.ui.removeCallbacks(isolationHeartbeatTask);
            if (a.getWindow() != null && !MobileFloatingMiniPlayer.isPlaying(a)) {
                a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            final WebView doomed = webView;
            webView = null;
            if (customFullscreenView != null && webContainer != null) {
                try {
                    webContainer.removeView(customFullscreenView);
                } catch (Throwable ignored) {
                }
                customFullscreenView = null;
            }
            if (doomed != null) {
                try {
                    if (doomed.getParent() instanceof ViewGroup) {
                        ((ViewGroup) doomed.getParent()).removeView(doomed);
                    }
                    doomed.onPause();
                } catch (Throwable ignored) {
                }
                a.ui.postDelayed(
                        () -> {
                            try {
                                doomed.stopLoading();
                                doomed.setWebChromeClient(null);
                                doomed.setWebViewClient(null);
                                doomed.removeJavascriptInterface("MarcoWebLive");
                                doomed.loadUrl("about:blank");
                                doomed.clearHistory();
                                doomed.destroy();
                            } catch (Throwable ignored) {
                            }
                        },
                        160L);
            }
        }

        private final class JsBridge {
            @JavascriptInterface
            public void onVideoPlaying(final int w, final int h, final boolean muted) {
                a.ui.post(
                        () -> {
                            if (closed) return;
                            videoPlayingObserved = true;
                            if (loadingPill != null
                                    && loadingPill.getVisibility() == View.VISIBLE) {
                                loadingPill.setVisibility(View.GONE);
                            }
                            if (unmutePill != null) {
                                unmutePill.setVisibility(muted ? View.VISIBLE : View.GONE);
                            }
                        });
            }

            @JavascriptInterface
            public void onMutedAutoplay() {
                a.ui.post(
                        () -> {
                            if (!closed && unmutePill != null) {
                                unmutePill.setVisibility(View.VISIBLE);
                            }
                        });
            }

            @JavascriptInterface
            public void onVideoBuffering() {
                a.ui.post(
                        () -> {
                            if (!closed && loadingPill != null && !videoPlayingObserved) {
                                loadingText.setText("正在缓冲网页直播流…");
                                loadingPill.setVisibility(View.VISIBLE);
                            }
                        });
            }
        }
    }
}
