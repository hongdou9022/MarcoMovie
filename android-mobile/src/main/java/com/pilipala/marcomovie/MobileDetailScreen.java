package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Immersive Mobile & Tablet Video Detail Screen (Day/Night {@link MobileTheme} +
 * {@link MobileIcons} + {@link MobileMotion}):
 * - Full-bleed poster hero at physical screen top with a persistent cinematic dark scrim so white
 *   hero typography, metadata pills, and floating vector controls stay crisp over any artwork
 * - Rounded Day/Night lower content surface ({@code bgCanvas} / borderless {@code bgCard} &
 *   {@code bgSubtle}) with animated synopsis expand/collapse, heart pop-bounce, progressive
 *   single-episode decluttering (hides sort/all-episodes on single-episode movies), smart
 *   single-line source pill, and scroll-preserving line/episode switching.
 */
final class MobileDetailScreen {
    private MobileDetailScreen() {}

    /** The player's existing show/detach lifecycle also owns the compact detail layout. */
    private static final class InlineSlot extends FrameLayout {
        Runnable onDisplayChanged;

        InlineSlot(MainActivity activity) {
            super(activity);
        }

        @Override
        public void setVisibility(int visibility) {
            boolean changed = getVisibility() != visibility;
            super.setVisibility(visibility);
            if (changed && onDisplayChanged != null) onDisplayChanged.run();
        }
    }

    private static int activeTmdbId = 0;
    private static boolean activeTmdbIsTv = true;
    private static String activeTmdbVideoKey = "";
    private static String activeTmdbOriginalTitle = "";
    private static String activeTmdbOriginalLang = "";
    private static String activeTmdbOriginCountries = "";
    private static String activeTmdbBackdropUrl = "";
    private static String activeTmdbGenres = "";
    private static String activeTmdbYear = "";
    private static String activeTmdbOverview = "";
    private static String activeTmdbCast = "";
    private static String activeDoubanYear = "";
    private static String activeDoubanCountries = "";
    private static String activeDoubanGenres = "";
    private static String activeDoubanCategory = "";
    private static String activeDoubanId = "";
    private static String activeDoubanVideoKey = "";
    private static volatile String activeDetailSiteKey = "";

    static String activeDetailSiteKey() {
        return activeDetailSiteKey;
    }

    static String activeTmdbKeyForVideo(Cms.Site site, Cms.Video video) {
        if (site == null || video == null || activeTmdbId <= 0) return "";
        if (!tmdbVideoKey(site, video).equals(activeTmdbVideoKey)) return "";
        return WatchHistory.formatTmdbKey(activeTmdbId, activeTmdbIsTv);
    }

    static String activeDoubanIdForVideo(Cms.Site site, Cms.Video video) {
        if (video == null) return "";
        if (site != null
                && !activeDoubanId.isEmpty()
                && tmdbVideoKey(site, video).equals(activeDoubanVideoKey)) {
            return activeDoubanId;
        }
        return WatchHistory.sanitizeDoubanId(video.doubanId);
    }

    static String activeMediaYearForVideo(Cms.Site site, Cms.Video video) {
        if (video == null) return "";
        if (site != null) {
            String key = tmdbVideoKey(site, video);
            if (key.equals(activeTmdbVideoKey)) {
                String ty = WatchHistory.sanitizeMediaYear(activeTmdbYear);
                if (!ty.isEmpty()) return ty;
            }
            if (key.equals(activeDoubanVideoKey)) {
                String dy = WatchHistory.sanitizeMediaYear(activeDoubanYear);
                if (!dy.isEmpty()) return dy;
            }
        }
        return WatchHistory.sanitizeMediaYear(video.year);
    }

    private static void backfillCanonicalIdentity(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            String tmdbKey,
            String doubanId,
            String mediaYear) {
        if (a == null || a.privateMode || site == null || video == null) return;
        if (site.key == null
                || site.key.isEmpty()
                || MobileCuratedDiscovery.isCuratedSite(site)
                || video.id == null
                || video.id.isEmpty()) {
            return;
        }
        String ct = WatchHistory.sanitizeTmdbKey(tmdbKey);
        String cd = WatchHistory.sanitizeDoubanId(doubanId);
        String cy = WatchHistory.sanitizeMediaYear(mediaYear);
        if (ct.isEmpty() && cd.isEmpty() && cy.isEmpty()) return;
        WatchHistory.enqueueEnrichIdentity(a.historyPersistence(), site.key, video.id, ct, cd, cy);
        if (a.inlinePlayer != null && !isInlinePlayerClosed(a.inlinePlayer)) {
            a.inlinePlayer.updateCanonicalIdentity(ct, cd, cy);
        }
        if (a.playingBookmark != null
                && Objects.equals(a.playingBookmark.site, site.key)
                && Objects.equals(a.playingBookmark.id, video.id)) {
            if (!ct.isEmpty()) a.playingBookmark.tmdbKey = ct;
            if (!cd.isEmpty()) a.playingBookmark.doubanId = cd;
            if (!cy.isEmpty()
                    && WatchHistory.sanitizeMediaYear(a.playingBookmark.mediaYear).isEmpty()) {
                a.playingBookmark.mediaYear = cy;
            }
        }
    }

    private static MobileDetailRoutePicker.DetailRouteSession activeRouteSession;
    private static final Map<Integer, TmdbService.EpisodeStill> activeTmdbEpisodes =
            new HashMap<>();
    private static final Map<String, String> activeAiEpisodeTitles = new HashMap<>();
    private static volatile String selectedEpisodeLine = "";
    private static volatile String selectedEpisodeLineId = "";
    private static volatile int selectedEpisodeLineIndex = -1;
    private static volatile int selectedEpisodeIndex = -1;
    private static volatile boolean userSelectedDetailTarget = false;
    private static boolean awaitingExplicitReselection = false;
    private static int activeDetailLineIndex = -1;
    private static int activeDetailPage = 0;
    private static boolean activeVideoDescending = false;
    private static java.lang.ref.WeakReference<DetailPostureHost> sActiveHost =
            new java.lang.ref.WeakReference<>(null);

    private static final int DETAIL_KIND_SINGLE_PORTRAIT = 0;
    private static final int DETAIL_KIND_TWO_PANE = 1;
    private static final int DETAIL_KIND_TABLETOP = 2;
    private static final int DETAIL_KIND_TABLET_PORTRAIT = 3;
    private static final int DETAIL_KIND_TABLET_LANDSCAPE = 4;

    private static boolean isJvmStubError(Throwable t) {
        Throwable cur = t;
        for (int i = 0; cur != null && i < 5; i++) {
            if (cur instanceof LinkageError) return true;
            String msg = cur.getMessage();
            if (msg != null && msg.contains("Stub!")) return true;
            if (cur.getCause() == cur) break;
            cur = cur.getCause();
        }
        return false;
    }

    private static void markMobileDetailScreen(MainActivity a) {
        if (a == null || a.current == null) return;
        try {
            a.current.mobileDetail = true;
        } catch (NoSuchFieldError ignored) {
        }
    }

    private static MobileWindowTracker safeWindowTracker(MainActivity a) {
        if (a == null) return null;
        try {
            return a.windowTracker;
        } catch (LinkageError ignored) {
            return null;
        }
    }

    private static boolean isInlinePlayerClosed(MobileInlinePlayer p) {
        if (p == null) return true;
        try {
            return p.isClosed();
        } catch (LinkageError ignored) {
            return false;
        }
    }

    private static void rebindLiveInlinePlayer(
            MainActivity a, FrameLayout slot, int targetW, int targetH, int topInsetPx) {
        if (a == null || a.inlinePlayer == null || slot == null) return;
        try {
            a.inlinePlayer.rebindHostSlot(slot, targetW, targetH, topInsetPx);
        } catch (LinkageError ignored) {
        }
    }

    private static void applyInlineSheetPosture(
            InlineDetailSheet sheet, MobilePostureLayout.Spec spec) {
        if (sheet == null || spec == null) return;
        try {
            sheet.applyPostureSpec(spec);
        } catch (LinkageError ignored) {
        }
    }

    private static void syncInlineSheetTitle(InlineDetailSheet sheet, String title) {
        if (sheet == null) return;
        try {
            sheet.syncTitleText(title);
        } catch (LinkageError ignored) {
        }
    }

    private static void resolveHdPortraitPosterCompat(
            MainActivity a,
            String rawTitle,
            String rawYear,
            String rawActor,
            String rawDirector,
            String rawPosterUrl,
            boolean allowThirdPartyLookup,
            MainActivity.Done<Bitmap> onResolved) {
        try {
            ImmersivePoster.resolveHdPortraitPoster(
                    a,
                    rawTitle,
                    rawYear,
                    rawActor,
                    rawDirector,
                    rawPosterUrl,
                    allowThirdPartyLookup,
                    onResolved);
        } catch (NoSuchMethodError e) {
            if (allowThirdPartyLookup) {
                ImmersivePoster.resolveHdPortraitPoster(
                        a, rawTitle, rawYear, rawActor, rawDirector, rawPosterUrl, onResolved);
            }
        }
    }

    private static MobileImmersiveBackdropView tryCreateImmersiveBackdrop(MainActivity a) {
        try {
            MobileImmersiveBackdropView view = new MobileImmersiveBackdropView(a);
            view.configureAppearance(
                    MobileImmersiveBackdropView.MODE_FULL_BLEED_PORTRAIT,
                    MobileImmersiveBackdropView.SCRIM_BOTTOM_CENTER,
                    true,
                    0xFF0A0B0E,
                    true);
            return view;
        } catch (Throwable t) {
            if (isJvmStubError(t)) return null;
            throw t;
        }
    }

    private static MobileArtisticTitleView tryCreateArtisticTitleView(MainActivity a) {
        try {
            MobileArtisticTitleView view = new MobileArtisticTitleView(a);
            view.configureLayout(200, 80, true, true, true, 1.0f, true);
            return view;
        } catch (Throwable t) {
            if (isJvmStubError(t)) return null;
            throw t;
        }
    }

    private static void disableClippingCompat(ViewGroup vg) {
        if (vg == null) return;
        try {
            vg.setClipChildren(false);
            vg.setClipToPadding(false);
        } catch (LinkageError ignored) {
        }
    }

    static int computeEpisodePillBouncePadPx(int pillHeightPx, float density) {
        float safeDensity = density > 0f ? density : 1f;
        int minPad = Math.round(8f * safeDensity);
        // MobileMotion.popBounce peaks up to 1.24x (+12% per side); reserve >= 14% headroom.
        int scalePad = Math.round(Math.max(0, pillHeightPx) * 0.14f);
        return Math.max(minPad, scalePad);
    }

    private static int computeEpisodePillBouncePadPx(MainActivity a) {
        int pillPx = resolveLiveMinTouchPx(a);
        float density =
                a != null && a.getResources() != null
                        ? a.getResources().getDisplayMetrics().density
                        : 1f;
        return computeEpisodePillBouncePadPx(pillPx, density);
    }

    private static boolean isHttpUrl(String url) {
        if (url == null) return false;
        String t = url.trim().toLowerCase(Locale.ROOT);
        return t.startsWith("http://") || t.startsWith("https://");
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String resolveDetailMediaType(Cms.Video v) {
        if (activeTmdbId > 0) {
            return activeTmdbIsTv ? "tv" : "movie";
        }
        if (v != null) {
            String tag = safeTrim(v.tag).toLowerCase(Locale.ROOT);
            if ("movie".equals(tag) || "tv".equals(tag)) return tag;
            if (v.lines != null) {
                for (Cms.Line line : v.lines) {
                    if (line != null && line.episodes != null && line.episodes.size() > 1) {
                        return "tv";
                    }
                }
            }
            String rem = safeTrim(v.remarks);
            if (rem.contains("集") || rem.contains("期") || rem.contains("更至")) {
                return "tv";
            }
        }
        return "";
    }

    private static String preferredLanguageForDetail(MainActivity a) {
        if (a != null) {
            String pref = safeTrim(a.mobilePrefs().getString(Prefs.TMDB_LANGUAGE, "zh-CN"));
            if (!pref.isEmpty()) return pref;
        }
        return "zh-CN";
    }

    private static void detachFromParent(View v) {
        if (v == null) return;
        ViewParent parent = v.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(v);
        }
    }

    static void attachLoadingStateInDetailsBody(
            TextView loadingState, LinearLayout detailsBody, boolean[] loadingDetached) {
        if (loadingState == null || detailsBody == null) return;
        if (loadingDetached != null && loadingDetached.length > 0) {
            loadingDetached[0] = false;
        }
        detachFromParent(loadingState);
        detailsBody.removeAllViews();
        loadingState.setVisibility(View.VISIBLE);
        detailsBody.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
    }

    static void ensureLoadingStateVisible(
            TextView loadingState, LinearLayout detailsBody, boolean[] loadingDetached) {
        if (loadingState == null) return;
        if (loadingDetached != null && loadingDetached.length > 0) {
            loadingDetached[0] = false;
        }
        if (loadingState.getParent() == null && detailsBody != null) {
            detailsBody.removeAllViews();
            detailsBody.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
        }
        loadingState.setVisibility(View.VISIBLE);
    }

    static MobilePostureLayout.Spec computeDetailPostureSpec(MainActivity a) {
        MobileWindowTracker tracker = safeWindowTracker(a);
        if (tracker != null) {
            return tracker.computeSpec(0, 0, 0, 0);
        }
        float density = 1f;
        float fontScale = 1f;
        int w = 1080;
        int h = 2400;
        int topInset = 0;
        int botInset = 0;
        boolean reduced = false;
        if (a != null) {
            try {
                if (a.getResources() != null && a.getResources().getDisplayMetrics() != null) {
                    density = Math.max(1f, a.getResources().getDisplayMetrics().density);
                }
                if (a.getResources() != null && a.getResources().getConfiguration() != null) {
                    fontScale = Math.max(0.75f, a.getResources().getConfiguration().fontScale);
                }
            } catch (Throwable ignored) {
            }
            w = Math.max(1, a.windowWidth());
            h = Math.max(1, a.windowHeight());
            topInset = Math.max(0, getStatusBarHeight(a));
            botInset = Math.max(0, a.navigationBarHeight());
            reduced = MobileMotion.isReduced(a);
        }
        MobileWindowState.WindowSnapshot snap =
                new MobileWindowState.WindowSnapshot(
                        w,
                        h,
                        density,
                        fontScale,
                        new MobileWindowState.InsetsPx(0, topInset, 0, botInset),
                        MobileWindowState.InsetsPx.EMPTY,
                        null,
                        MobileWindowState.FoldFeatureInfo.NONE,
                        false,
                        reduced);
        return MobilePostureLayout.compute(snap, 0, 0, 0, 0);
    }

    static int resolveLiveMinTouchPx(MainActivity a) {
        MobilePostureLayout.Spec spec = computeDetailPostureSpec(a);
        if (spec != null && spec.minTouchTargetPx > 0) {
            return spec.minTouchTargetPx;
        }
        return a != null ? a.dp(48) : 48;
    }

    static int getActiveDetailLineIndex() {
        return activeDetailLineIndex;
    }

    static int getActiveDetailEpisodeIndex() {
        return selectedEpisodeIndex;
    }

    static MobilePostureLayout.Spec getActiveDetailSpec() {
        DetailPostureHost host = sActiveHost.get();
        return host != null ? host.activeSpec : null;
    }

    static MobileArtisticTitleView getActiveTitleView() {
        DetailPostureHost host = sActiveHost.get();
        return host != null ? host.artisticTitleView : null;
    }

    static MobileImmersiveBackdropView getActiveBackdropView() {
        DetailPostureHost host = sActiveHost.get();
        return host != null ? host.immersiveBackdrop : null;
    }

    static View getActivePrimaryPlayView() {
        DetailPostureHost host = sActiveHost.get();
        if (host == null || host.root == null) return null;
        return host.root.findViewWithTag("detail-play");
    }

    static int getActiveDetailScrollY() {
        DetailPostureHost host = sActiveHost.get();
        if (host == null) return 0;
        if (host.inlineSheetRef != null
                && host.inlineSheetRef[0] != null
                && host.inlineSheetRef[0].contentScroll != null
                && host.inlineSlot != null
                && host.inlineSlot.getVisibility() == View.VISIBLE
                && host.currentLayoutKind != DETAIL_KIND_TWO_PANE
                && host.currentLayoutKind != DETAIL_KIND_TABLETOP) {
            return host.inlineSheetRef[0].contentScroll.getScrollY();
        }
        if (host.currentLayoutKind == DETAIL_KIND_TWO_PANE
                || host.currentLayoutKind == DETAIL_KIND_TABLETOP) {
            return host.secondaryScrollView != null ? host.secondaryScrollView.getScrollY() : 0;
        }
        return host.scrollView != null ? host.scrollView.getScrollY() : 0;
    }

    /**
     * Container-only posture relayout for fold/unfold/rotate/split-screen changes. Preserves loaded
     * video, TMDB metadata, line/episode selection, scroll offset, and any live {@link
     * MobileInlinePlayer} instance without rebuilding the detail screen or engine.
     */
    static void relayoutForCurrentPosture(MainActivity a) {
        if (a == null || a.isFinishing()) return;
        DetailPostureHost host = sActiveHost.get();
        if (host == null || host.a != a || host.generation != a.generation || host.root != a.root) {
            return;
        }
        if (host.inSystemPip) return;
        MobilePostureLayout.Spec spec = computeDetailPostureSpec(a);
        host.applyPostureLayout(spec);
    }

    static boolean isShowingVideo(MainActivity a, Cms.Site s, Cms.Video v) {
        if (a == null || s == null || v == null) return false;
        DetailPostureHost host = sActiveHost.get();
        if (host == null || host.a != a || host.generation != a.generation || host.root != a.root) {
            return false;
        }
        Cms.Site curS =
                host.activeSiteRef != null && host.activeSiteRef.length > 0
                        ? host.activeSiteRef[0]
                        : null;
        Cms.Video curV =
                host.activeVideoRef != null && host.activeVideoRef.length > 0
                        ? host.activeVideoRef[0]
                        : null;
        if (curS == null || curV == null) return false;
        if (!Objects.equals(curS.key, s.key)) return false;
        String curId = curV.id == null ? "" : curV.id.trim();
        String wantId = v.id == null ? "" : v.id.trim();
        if (!curId.isEmpty() && !wantId.isEmpty()) {
            return curId.equals(wantId);
        }
        String curTitle = curV.title == null ? "" : curV.title.trim();
        String wantTitle = v.title == null ? "" : v.title.trim();
        return !curTitle.isEmpty() && curTitle.equals(wantTitle);
    }

    static void setSystemPipMode(MainActivity a, boolean inPip) {
        if (a == null) return;
        DetailPostureHost host = sActiveHost.get();
        if (host == null || host.a != a || host.generation != a.generation || host.root != a.root) {
            return;
        }
        host.setSystemPipMode(inPip);
    }

    private static final class DetailPostureHost {
        final MainActivity a;
        int generation;
        final FrameLayout root;
        final LinearLayout outerStack;
        final InlineSlot inlineSlot;
        final FrameLayout stageFrame;
        final PortraitBackdropView portraitBackdrop;
        final MobileImmersiveBackdropView immersiveBackdrop;
        final PosterHookImageView posterHook;
        final ScrollView scrollView;
        final ScrollView secondaryScrollView;
        final LinearLayout mainCol;
        final FrameLayout heroStage;
        final LinearLayout heroCopyCol;
        final MobileArtisticTitleView artisticTitleView;
        final TextView titleView;
        final LinearLayout pillsRow;
        final LinearLayout lowerBody;
        final HorizontalScrollView ratingScroll;
        final LinearLayout playBtnWrap;
        final LinearLayout synopsisWrap;
        final TextView loadingState;
        final LinearLayout detailsBody;
        final TextView posterTitle;
        final LinearLayout topNavRow;
        final FrameLayout backBtn;
        final LinearLayout sourceTopPill;
        final LinearLayout rightActionPill;
        final FrameLayout downloadTopBtn;
        final FrameLayout favTopBtn;
        final InlineDetailSheet[] inlineSheetRef;
        final int[] beforeInlineScroll;
        final Cms.Video[] activeVideoRef;
        final Cms.Site[] activeSiteRef;
        final Runnable rebindArtworkAndLogo;
        final boolean[] loadingDetached;
        MobilePostureLayout.Spec activeSpec;
        int currentLayoutKind = -1;
        int lastTitleMaxWidthPx = 0;
        int lastHeroStageWidthPx = 0;
        int lastHeroStageHeightPx = 0;
        int lastHeroCopyBaseLeftPad = 0;
        int lastHeroCopyBaseRightPad = 0;
        boolean lastHeroCentered = true;
        boolean lastHeroDarkBackdrop = true;
        boolean lastPortraitAmbientActive = false;

        DetailPostureHost(
                MainActivity a,
                int generation,
                FrameLayout root,
                LinearLayout outerStack,
                InlineSlot inlineSlot,
                FrameLayout stageFrame,
                PortraitBackdropView portraitBackdrop,
                MobileImmersiveBackdropView immersiveBackdrop,
                PosterHookImageView posterHook,
                ScrollView scrollView,
                ScrollView secondaryScrollView,
                LinearLayout mainCol,
                FrameLayout heroStage,
                LinearLayout heroCopyCol,
                MobileArtisticTitleView artisticTitleView,
                TextView titleView,
                LinearLayout pillsRow,
                LinearLayout lowerBody,
                HorizontalScrollView ratingScroll,
                LinearLayout playBtnWrap,
                LinearLayout synopsisWrap,
                TextView loadingState,
                LinearLayout detailsBody,
                TextView posterTitle,
                LinearLayout topNavRow,
                FrameLayout backBtn,
                LinearLayout sourceTopPill,
                LinearLayout rightActionPill,
                FrameLayout downloadTopBtn,
                FrameLayout favTopBtn,
                InlineDetailSheet[] inlineSheetRef,
                int[] beforeInlineScroll,
                Cms.Video[] activeVideoRef,
                Cms.Site[] activeSiteRef,
                Runnable rebindArtworkAndLogo,
                boolean[] loadingDetached) {
            this.a = a;
            this.generation = generation;
            this.root = root;
            this.outerStack = outerStack;
            this.inlineSlot = inlineSlot;
            this.stageFrame = stageFrame;
            this.portraitBackdrop = portraitBackdrop;
            this.immersiveBackdrop = immersiveBackdrop;
            this.posterHook = posterHook;
            this.scrollView = scrollView;
            this.secondaryScrollView = secondaryScrollView;
            this.mainCol = mainCol;
            this.heroStage = heroStage;
            this.heroCopyCol = heroCopyCol;
            this.artisticTitleView = artisticTitleView;
            this.titleView = titleView;
            this.pillsRow = pillsRow;
            this.lowerBody = lowerBody;
            this.ratingScroll = ratingScroll;
            this.playBtnWrap = playBtnWrap;
            this.synopsisWrap = synopsisWrap;
            this.loadingState = loadingState;
            this.detailsBody = detailsBody;
            this.posterTitle = posterTitle;
            this.topNavRow = topNavRow;
            this.backBtn = backBtn;
            this.sourceTopPill = sourceTopPill;
            this.rightActionPill = rightActionPill;
            this.downloadTopBtn = downloadTopBtn;
            this.favTopBtn = favTopBtn;
            this.inlineSheetRef = inlineSheetRef;
            this.beforeInlineScroll = beforeInlineScroll;
            this.activeVideoRef = activeVideoRef;
            this.activeSiteRef = activeSiteRef;
            this.rebindArtworkAndLogo = rebindArtworkAndLogo;
            this.loadingDetached = loadingDetached;
        }

        static boolean isTabletLandscapeTwoPane(MobilePostureLayout.Spec spec) {
            return spec != null
                    && spec.posture == MobilePostureLayout.Posture.TABLET_LANDSCAPE
                    && spec.detailIsTwoPane;
        }

        private int classifyKind(MobilePostureLayout.Spec spec) {
            if (spec == null) return DETAIL_KIND_SINGLE_PORTRAIT;
            if (spec.detailIsTabletop) return DETAIL_KIND_TABLETOP;
            if (spec.detailIsTwoPane) return DETAIL_KIND_TWO_PANE;
            if (spec.detailMode == MobilePostureLayout.HeroLayoutMode.TABLET_LANDSCAPE_STAGE_16_9) {
                return DETAIL_KIND_TABLET_LANDSCAPE;
            }
            if (spec.detailMode == MobilePostureLayout.HeroLayoutMode.TABLET_PORTRAIT_LEFT_REVEAL) {
                return DETAIL_KIND_TABLET_PORTRAIT;
            }
            return DETAIL_KIND_SINGLE_PORTRAIT;
        }

        void syncAmbientRightClearance() {
            if (immersiveBackdrop == null || artisticTitleView == null || activeSpec == null) {
                return;
            }
            if (currentLayoutKind != DETAIL_KIND_TABLET_LANDSCAPE
                    && currentLayoutKind != DETAIL_KIND_TABLET_PORTRAIT) {
                return;
            }
            boolean active = immersiveBackdrop.isPortraitAmbientExtensionActive();
            int clearance = active ? immersiveBackdrop.getRecommendedTextRightClearancePx() : 0;
            int nextRightPad = Math.max(lastHeroCopyBaseRightPad, clearance);
            if (heroCopyCol.getPaddingRight() != nextRightPad) {
                heroCopyCol.setPadding(
                        heroCopyCol.getPaddingLeft(),
                        heroCopyCol.getPaddingTop(),
                        nextRightPad,
                        heroCopyCol.getPaddingBottom());
            }
            int availW =
                    Math.max(
                            a.dp(140),
                            lastHeroStageWidthPx - lastHeroCopyBaseLeftPad - nextRightPad);
            int targetMaxW = Math.min(activeSpec.detailHeroTitleMaxWidthPx, availW);
            if (targetMaxW != lastTitleMaxWidthPx || active != lastPortraitAmbientActive) {
                lastTitleMaxWidthPx = targetMaxW;
                lastPortraitAmbientActive = active;
                MobileTheme.Palette p = MobileTheme.of(a);
                boolean reduced =
                        MobileMotion.isReduced(a)
                                || (safeWindowTracker(a) != null
                                        && safeWindowTracker(a).currentSnapshot().reducedMotion);
                artisticTitleView.configureLayout(
                        targetMaxW,
                        activeSpec.detailHeroTitleMaxHeightPx,
                        lastHeroCentered,
                        lastHeroDarkBackdrop,
                        p.isDark,
                        activeSpec.fontScale,
                        reduced);
            }
        }

        private boolean relayoutInProgress;
        private boolean lastPlayingInline;
        private boolean inSystemPip;
        private final List<View> pipHiddenViews = new ArrayList<>();
        private final List<Integer> pipHiddenVisibilities = new ArrayList<>();
        private final List<View> pipExpandedAncestors = new ArrayList<>();
        private final List<ViewGroup.LayoutParams> pipSavedAncestorLps = new ArrayList<>();
        private android.graphics.drawable.Drawable pipSavedRootBg;
        private int pipSavedScrollY;
        private ScrollView activeScrollView;

        void setSystemPipMode(boolean inPip) {
            if (this.inSystemPip == inPip) return;
            this.inSystemPip = inPip;
            if (inPip) {
                pipHiddenViews.clear();
                pipHiddenVisibilities.clear();
                pipExpandedAncestors.clear();
                pipSavedAncestorLps.clear();
                pipSavedScrollY = scrollView != null ? scrollView.getScrollY() : 0;
                if (scrollView != null && pipSavedScrollY != 0) {
                    scrollView.scrollTo(0, 0);
                }
                pipSavedRootBg = root.getBackground();
                root.setBackgroundColor(Color.BLACK);
                View cur = inlineSlot;
                while (cur != null && cur != root) {
                    ViewParent vp = cur.getParent();
                    if (!(vp instanceof ViewGroup)) break;
                    ViewGroup parent = (ViewGroup) vp;
                    for (int i = 0; i < parent.getChildCount(); i++) {
                        View sibling = parent.getChildAt(i);
                        if (sibling != cur && sibling.getVisibility() != View.GONE) {
                            pipHiddenViews.add(sibling);
                            pipHiddenVisibilities.add(sibling.getVisibility());
                            sibling.setVisibility(View.GONE);
                        }
                    }
                    ViewGroup.LayoutParams oldLp = cur.getLayoutParams();
                    pipExpandedAncestors.add(cur);
                    pipSavedAncestorLps.add(oldLp);
                    ViewGroup.LayoutParams fullLp;
                    if (parent instanceof LinearLayout) {
                        fullLp = new LinearLayout.LayoutParams(-1, -1);
                    } else if (parent instanceof FrameLayout) {
                        fullLp = new FrameLayout.LayoutParams(-1, -1);
                    } else {
                        fullLp = new ViewGroup.LayoutParams(-1, -1);
                    }
                    cur.setLayoutParams(fullLp);
                    if (parent == root) break;
                    cur = parent;
                }
            } else {
                root.setBackground(pipSavedRootBg);
                pipSavedRootBg = null;
                for (int i = pipExpandedAncestors.size() - 1; i >= 0; i--) {
                    View v = pipExpandedAncestors.get(i);
                    ViewGroup.LayoutParams lp = pipSavedAncestorLps.get(i);
                    if (v != null && lp != null) {
                        v.setLayoutParams(lp);
                    }
                }
                for (int i = 0; i < pipHiddenViews.size(); i++) {
                    View v = pipHiddenViews.get(i);
                    int vis = pipHiddenVisibilities.get(i);
                    if (v != null) v.setVisibility(vis);
                }
                pipHiddenViews.clear();
                pipHiddenVisibilities.clear();
                pipExpandedAncestors.clear();
                pipSavedAncestorLps.clear();
                final int restoreY = pipSavedScrollY;
                pipSavedScrollY = 0;
                if (scrollView != null && restoreY > 0) {
                    scrollView.post(() -> scrollView.scrollTo(0, restoreY));
                }
            }
        }

        void syncInlineDisplayState() {
            if (relayoutInProgress || inSystemPip) return;
            if (activeSpec == null) {
                activeSpec = computeDetailPostureSpec(a);
            }
            applyPostureLayout(activeSpec);
        }

        void applyPostureLayout(MobilePostureLayout.Spec spec) {
            if (relayoutInProgress || inSystemPip) return;
            relayoutInProgress = true;
            try {
                applyPostureLayoutInner(spec);
            } finally {
                relayoutInProgress = false;
            }
        }

        private void applyPostureLayoutInner(MobilePostureLayout.Spec spec) {
            if (spec == null) spec = computeDetailPostureSpec(a);
            final MobileTheme.Palette p = MobileTheme.of(a);
            final int kind = classifyKind(spec);
            final boolean playingInline =
                    inlineSlot.getVisibility() == View.VISIBLE
                            || (a.inlinePlayer != null && !isInlinePlayerClosed(a.inlinePlayer));
            final boolean enteringInline = !lastPlayingInline && playingInline;
            final boolean exitingInline = lastPlayingInline && !playingInline;
            lastPlayingInline = playingInline;
            final boolean reduced =
                    MobileMotion.isReduced(a)
                            || (safeWindowTracker(a) != null
                                    && safeWindowTracker(a).currentSnapshot().reducedMotion);

            final int savedPrimaryY = scrollView.getScrollY();
            final int savedScrollY;
            if (activeScrollView != null) {
                savedScrollY = activeScrollView.getScrollY();
            } else if (a.scroll instanceof ScrollView) {
                savedScrollY = ((ScrollView) a.scroll).getScrollY();
            } else {
                savedScrollY = savedPrimaryY;
            }
            View lineScrollView = detailsBody.findViewWithTag("detail-line-scroll");
            final int savedLineX =
                    lineScrollView instanceof HorizontalScrollView
                            ? lineScrollView.getScrollX()
                            : 0;

            activeSpec = spec;
            int prevLayoutKind = currentLayoutKind;
            currentLayoutKind = kind;

            // Enforce >= 48dp touch targets on top navigation chrome and primary play CTA
            int minTouch =
                    (spec != null && spec.minTouchTargetPx > 0) ? spec.minTouchTargetPx : a.dp(48);
            updateTopChromeTouchTargets(minTouch);

            // Fast-path when single-column inline playback is ALREADY mounted (with
            // InlineDetailSheet
            // open) and stays in the same layout kind across orientation settle or inset updates:
            // update inline bounds and sheet posture IN PLACE without detaching
            // outerStack/inlineSlot
            // (avoiding SurfaceView destruction & stall!).
            if (playingInline
                    && kind == prevLayoutKind
                    && kind != DETAIL_KIND_TWO_PANE
                    && kind != DETAIL_KIND_TABLETOP
                    && outerStack.getParent() == root
                    && inlineSlot.getParent() == outerStack
                    && inlineSheetRef[0] != null
                    && inlineSheetRef[0].getParent() == stageFrame
                    && scrollView.getVisibility() == View.GONE) {
                int safeL = Math.max(0, spec.combinedSafeInsetsPx.left);
                int safeT = Math.max(getStatusBarHeight(a), spec.combinedSafeInsetsPx.top);
                int safeR = Math.max(0, spec.combinedSafeInsetsPx.right);
                int safeB = Math.max(0, spec.combinedSafeInsetsPx.bottom);
                int hPad = Math.max(a.dp(16), spec.horizontalMarginPx);
                int padL = Math.max(hPad, safeL + a.dp(12));
                int padR = Math.max(hPad, safeR + a.dp(12));
                int targetInlineW = spec.windowWidthPx;
                int targetInlineH =
                        Math.max(
                                a.dp(180),
                                Math.min(
                                        Math.round(spec.windowHeightPx * 0.48f),
                                        Math.round(targetInlineW * 9f / 16f) + safeT));
                rebindLiveInlinePlayer(a, inlineSlot, targetInlineW, targetInlineH, safeT);
                lowerBody.setPadding(padL, 0, padR, safeB + a.dp(40));
                if (inlineSheetRef[0] != null) {
                    applyInlineSheetPosture(inlineSheetRef[0], spec);
                }
                topNavRow.setVisibility(View.GONE);
                return;
            }

            // Fast-path when two-pane inline playback (Tablet Landscape / Book / Unfolded) is
            // already mounted and stays in two-pane mode across inset/focus settles: update inline
            // dimensions IN PLACE without detaching inlineSlot or tearing down the columns.
            if (playingInline
                    && kind == DETAIL_KIND_TWO_PANE
                    && prevLayoutKind == DETAIL_KIND_TWO_PANE
                    && inlineSlot.getParent() == mainCol
                    && scrollView.getVisibility() == View.VISIBLE) {
                int safeL = Math.max(0, spec.combinedSafeInsetsPx.left);
                int safeT = Math.max(getStatusBarHeight(a), spec.combinedSafeInsetsPx.top);
                int gapW =
                        (spec.hingeRectPx != null && spec.hingeRectPx.width() > 0)
                                ? Math.max(a.dp(16), spec.hingeRectPx.width())
                                : (isTabletLandscapeTwoPane(spec) ? a.dp(20) : a.dp(16));
                int leftW;
                if (spec.hingeRectPx != null && spec.hingeRectPx.width() > 0) {
                    leftW = Math.max(a.dp(160), spec.hingeRectPx.left);
                } else {
                    int primaryW =
                            spec.primaryPanePx != null && spec.primaryPanePx.width() > 0
                                    ? spec.primaryPanePx.width() + safeL
                                    : Math.round((spec.windowWidthPx - gapW) * 0.45f);
                    leftW =
                            Math.max(
                                    a.dp(180),
                                    Math.min(spec.windowWidthPx - a.dp(180) - gapW, primaryW));
                }
                int inlineLeftH =
                        Math.max(
                                a.dp(150),
                                Math.min(
                                        Math.round(spec.windowHeightPx * 0.52f),
                                        Math.round(leftW * 9f / 16f) + safeT));
                ViewGroup.LayoutParams ilp = inlineSlot.getLayoutParams();
                if (ilp != null && ilp.height != inlineLeftH) {
                    ilp.height = inlineLeftH;
                    inlineSlot.setLayoutParams(ilp);
                }
                rebindLiveInlinePlayer(a, inlineSlot, leftW, inlineLeftH, safeT);
                topNavRow.setVisibility(View.GONE);
                return;
            }

            // Preserve live MpvPlayer TextureView SurfaceTexture across posture reparenting
            // (e.g. phone landscape->portrait settle after returning from fullscreen) so
            // detachFromParent(inlineSlot) never triggers vo="null" / HEVC decoder flush / DV5
            // RPU wipe.
            final VideoOutput.RetainedSurface reparentedMpvSurface =
                    (playingInline && a.inlinePlayer != null)
                            ? a.inlinePlayer.preserveTextureForReparent()
                            : null;
            try {
                // Detach all reusable subtrees WITHOUT destroying children inside detailsBody,
                // playBtnWrap, synopsisWrap, ratingScroll, or inlineSlot!
                if (inlineSheetRef[0] != null) {
                    inlineSheetRef[0].close(lowerBody);
                }
                detachFromParent(outerStack);
                detachFromParent(stageFrame);
                detachFromParent(inlineSlot);
                detachFromParent(portraitBackdrop);
                if (immersiveBackdrop != null) detachFromParent(immersiveBackdrop);
                detachFromParent(posterHook);
                detachFromParent(scrollView);
                detachFromParent(secondaryScrollView);
                detachFromParent(mainCol);
                detachFromParent(heroStage);
                detachFromParent(heroCopyCol);
                detachFromParent(lowerBody);
                detachFromParent(ratingScroll);
                detachFromParent(playBtnWrap);
                detachFromParent(synopsisWrap);
                detachFromParent(loadingState);
                detachFromParent(detailsBody);
                detachFromParent(topNavRow);
                if (inlineSheetRef[0] != null) detachFromParent(inlineSheetRef[0]);

                root.removeAllViews();
                outerStack.removeAllViews();
                stageFrame.removeAllViews();
                mainCol.removeAllViews();
                heroStage.removeAllViews();
                lowerBody.removeAllViews();
                scrollView.removeAllViews();
                secondaryScrollView.removeAllViews();

                // Keep hidden posterHook attached for bitmap resolution & postcard thumbnail lookup
                root.addView(
                        posterHook,
                        new FrameLayout.LayoutParams(posterHook.targetW, posterHook.targetH));

                int safeL = Math.max(0, spec.combinedSafeInsetsPx.left);
                int safeT = Math.max(getStatusBarHeight(a), spec.combinedSafeInsetsPx.top);
                int safeR = Math.max(0, spec.combinedSafeInsetsPx.right);
                int safeB = Math.max(a.navigationBarHeight(), spec.combinedSafeInsetsPx.bottom);
                int hMargin = Math.max(a.dp(16), spec.horizontalMarginPx);

                // Common inline visibility toggles
                final boolean tabletLandTwoPane = isTabletLandscapeTwoPane(spec);
                portraitBackdrop.setInlinePoster(playingInline);
                View inlineDownload = detailsBody.findViewWithTag("inline-episode-download");
                if (inlineDownload != null) {
                    inlineDownload.setVisibility(
                            (playingInline || tabletLandTwoPane) ? View.VISIBLE : View.GONE);
                }
                View castView = synopsisWrap.findViewWithTag("detail-cast-text");
                if (castView instanceof TextView) {
                    boolean hasCast = !TextUtils.isEmpty(((TextView) castView).getText());
                    if (tabletLandTwoPane && hasCast) {
                        castView.setVisibility(View.VISIBLE);
                    }
                }
                View descView = synopsisWrap.findViewWithTag("detail-synopsis-text");
                if (descView instanceof TextView) {
                    TextView dtv = (TextView) descView;
                    if (dtv.getMaxLines() <= 5) {
                        dtv.setMaxLines(tabletLandTwoPane ? 5 : 3);
                    }
                }

                if (kind == DETAIL_KIND_TWO_PANE) {
                    int leftW;
                    int gapW;
                    boolean hasPhysicalHinge =
                            spec.hingeRectPx != null && spec.hingeRectPx.width() > 0;
                    if (hasPhysicalHinge) {
                        leftW = Math.max(a.dp(160), spec.hingeRectPx.left);
                        gapW = Math.max(a.dp(16), spec.hingeRectPx.width());
                    } else {
                        gapW = tabletLandTwoPane ? a.dp(20) : a.dp(16);
                        int primaryW =
                                spec.primaryPanePx != null && spec.primaryPanePx.width() > 0
                                        ? spec.primaryPanePx.width() + safeL
                                        : Math.round((spec.windowWidthPx - gapW) * 0.45f);
                        leftW =
                                Math.max(
                                        a.dp(180),
                                        Math.min(spec.windowWidthPx - a.dp(180) - gapW, primaryW));
                    }
                    int rightW = Math.max(a.dp(160), spec.windowWidthPx - leftW - gapW);

                    LinearLayout twoPaneRow = a.row();
                    twoPaneRow.setTag("detail-two-pane-root");

                    // Left Pane: top = 16:9 mini-player / preview stage; bottom = title, ratings,
                    // primary Play CTA, synopsis & cast/crew.
                    FrameLayout leftPane = new FrameLayout(a);
                    scrollView.setVisibility(View.VISIBLE);
                    scrollView.addView(mainCol, new ScrollView.LayoutParams(-1, -2));

                    int leftPadL = Math.max(hMargin, safeL + a.dp(tabletLandTwoPane ? 16 : 12));
                    int leftPadR = a.dp(tabletLandTwoPane ? 14 : 12);
                    int topSafeForBack = safeT + minTouch + a.dp(14);
                    int leftMediaH =
                            tabletLandTwoPane
                                    ? Math.max(
                                            a.dp(200),
                                            Math.min(
                                                    Math.round(spec.windowHeightPx * 0.50f),
                                                    Math.round(leftW * 9f / 16f) + safeT))
                                    : Math.max(
                                            Math.max(a.dp(180), topSafeForBack + a.dp(96)),
                                            Math.min(
                                                    Math.round(spec.windowHeightPx * 0.56f),
                                                    Math.round(leftW * 9f / 16f) + a.dp(88)));
                    int inlineLeftH =
                            Math.max(
                                    a.dp(150),
                                    Math.min(
                                            Math.round(spec.windowHeightPx * 0.52f),
                                            Math.round(leftW * 9f / 16f) + safeT));

                    if (playingInline) {
                        inlineSlot.setVisibility(View.VISIBLE);
                        mainCol.addView(inlineSlot, new LinearLayout.LayoutParams(-1, inlineLeftH));
                        rebindLiveInlinePlayer(a, inlineSlot, leftW, inlineLeftH, safeT);
                        heroCopyCol.setGravity(Gravity.LEFT);
                        heroCopyCol.setPadding(leftPadL, a.dp(14), leftPadR, a.dp(6));
                        pillsRow.setGravity(Gravity.LEFT);
                        mainCol.addView(heroCopyCol, new LinearLayout.LayoutParams(-1, -2));
                    } else if (tabletLandTwoPane) {
                        // Tablet landscape: clean 16:9 media stage at top-left (swaps in-place into
                        // inline mini-player on play), with title/tags/ratings/synopsis/cast below.
                        inlineSlot.setVisibility(View.GONE);
                        if (immersiveBackdrop != null) {
                            immersiveBackdrop.setVisibility(View.VISIBLE);
                            immersiveBackdrop.configureAppearance(
                                    MobileImmersiveBackdropView.MODE_WIDE_LANDSCAPE_16_9,
                                    MobileImmersiveBackdropView.SCRIM_NONE,
                                    p.isDark,
                                    p.bgCanvas,
                                    reduced);
                            heroStage.addView(
                                    immersiveBackdrop, new FrameLayout.LayoutParams(-1, -1));
                        } else {
                            heroStage.addView(
                                    portraitBackdrop, new FrameLayout.LayoutParams(-1, -1));
                        }
                        mainCol.addView(heroStage, new LinearLayout.LayoutParams(-1, leftMediaH));
                        heroCopyCol.setGravity(Gravity.LEFT);
                        heroCopyCol.setPadding(leftPadL, a.dp(14), leftPadR, a.dp(6));
                        pillsRow.setGravity(Gravity.LEFT);
                        mainCol.addView(heroCopyCol, new LinearLayout.LayoutParams(-1, -2));
                    } else {
                        inlineSlot.setVisibility(View.GONE);
                        if (immersiveBackdrop != null) {
                            immersiveBackdrop.setVisibility(View.VISIBLE);
                            immersiveBackdrop.configureAppearance(
                                    spec.detailHeroPreferLandscapeArt
                                            ? MobileImmersiveBackdropView.MODE_WIDE_LANDSCAPE_16_9
                                            : MobileImmersiveBackdropView.MODE_FULL_BLEED_PORTRAIT,
                                    MobileImmersiveBackdropView.SCRIM_BOTTOM_CENTER,
                                    p.isDark,
                                    p.bgCanvas,
                                    reduced);
                            heroStage.addView(
                                    immersiveBackdrop, new FrameLayout.LayoutParams(-1, -1));
                        } else {
                            heroStage.addView(
                                    portraitBackdrop, new FrameLayout.LayoutParams(-1, -1));
                        }
                        heroCopyCol.setGravity(Gravity.LEFT);
                        heroCopyCol.setPadding(leftPadL, topSafeForBack, leftPadR, a.dp(14));
                        pillsRow.setGravity(Gravity.LEFT);
                        heroStage.addView(
                                heroCopyCol,
                                new FrameLayout.LayoutParams(
                                        -1, -2, Gravity.BOTTOM | Gravity.LEFT));
                        mainCol.addView(heroStage, new LinearLayout.LayoutParams(-1, leftMediaH));
                    }

                    LinearLayout leftMetaCol = a.vertical();
                    leftMetaCol.setPadding(leftPadL, a.dp(10), leftPadR, safeB + a.dp(28));
                    ratingScroll.setVisibility(View.VISIBLE);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                    rLp.bottomMargin = a.dp(12);
                    leftMetaCol.addView(ratingScroll, rLp);

                    playBtnWrap.setVisibility(playingInline ? View.GONE : View.VISIBLE);
                    leftMetaCol.addView(playBtnWrap, new LinearLayout.LayoutParams(-1, -2));

                    LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(-1, -2);
                    synLp.topMargin = a.dp(12);
                    leftMetaCol.addView(synopsisWrap, synLp);
                    mainCol.addView(leftMetaCol, new LinearLayout.LayoutParams(-1, -2));

                    leftPane.addView(scrollView, new FrameLayout.LayoutParams(-1, -1));
                    twoPaneRow.addView(leftPane, new LinearLayout.LayoutParams(leftW, -1));

                    // Empty Hinge / Cabin Gap Spacer (with subtle 1px hairline on non-hinged
                    // tablet)
                    FrameLayout hingeSpacer = new FrameLayout(a);
                    hingeSpacer.setTag("detail-hinge-spacer");
                    hingeSpacer.setClickable(false);
                    hingeSpacer.setFocusable(false);
                    if (tabletLandTwoPane && !hasPhysicalHinge) {
                        View dividerLine = new View(a);
                        dividerLine.setBackgroundColor(p.hairline);
                        FrameLayout.LayoutParams dlp =
                                new FrameLayout.LayoutParams(
                                        MobileTheme.hairlinePx(a), -1, Gravity.CENTER_HORIZONTAL);
                        dlp.topMargin = safeT + a.dp(12);
                        dlp.bottomMargin = safeB + a.dp(16);
                        hingeSpacer.addView(dividerLine, dlp);
                    }
                    twoPaneRow.addView(hingeSpacer, new LinearLayout.LayoutParams(gapW, -1));

                    // Right Pane: Scrollable Routes, Episodes & Download (`detail-episodes`)
                    FrameLayout rightPane = new FrameLayout(a);
                    lowerBody.setBackgroundColor(p.bgCanvas);
                    int rightTopPad =
                            playingInline ? (safeT + a.dp(14)) : (safeT + minTouch + a.dp(14));
                    lowerBody.setPadding(
                            a.dp(tabletLandTwoPane ? 8 : 12),
                            rightTopPad,
                            Math.max(hMargin, safeR + a.dp(tabletLandTwoPane ? 18 : 12)),
                            safeB + a.dp(32));
                    if (!loadingDetached[0]) {
                        lowerBody.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
                    }
                    LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(-1, -2);
                    detLp.topMargin = a.dp(4);
                    lowerBody.addView(detailsBody, detLp);
                    secondaryScrollView.addView(lowerBody, new ScrollView.LayoutParams(-1, -2));
                    rightPane.addView(secondaryScrollView, new FrameLayout.LayoutParams(-1, -1));
                    twoPaneRow.addView(rightPane, new LinearLayout.LayoutParams(rightW, -1));

                    root.addView(twoPaneRow, new FrameLayout.LayoutParams(-1, -1));

                    // Top nav bar spans full width with empty flexible spacer over hinge
                    FrameLayout.LayoutParams navLp =
                            new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
                    navLp.setMargins(
                            Math.max(a.dp(16), safeL + a.dp(8)),
                            safeT + a.dp(6),
                            Math.max(a.dp(16), safeR + a.dp(8)),
                            0);
                    topNavRow.setVisibility(playingInline ? View.GONE : View.VISIBLE);
                    root.addView(topNavRow, navLp);

                    a.scroll = secondaryScrollView;
                    lastHeroStageWidthPx = leftW;
                    lastHeroStageHeightPx = playingInline ? inlineLeftH : leftMediaH;
                    lastHeroCopyBaseLeftPad = leftPadL;
                    lastHeroCopyBaseRightPad = leftPadR;
                    lastHeroCentered = false;
                    // On tablet landscape (and when playing inline), heroCopyCol sits on bgCanvas
                    // rather than overlaid on dark hero artwork, so title ink follows theme.
                    boolean titleOverDarkArtwork = !playingInline && !tabletLandTwoPane;
                    lastHeroDarkBackdrop = titleOverDarkArtwork || p.isDark;
                    int twoPaneTitleMaxH =
                            (playingInline || tabletLandTwoPane)
                                    ? spec.detailHeroTitleMaxHeightPx
                                    : Math.min(
                                            spec.detailHeroTitleMaxHeightPx,
                                            Math.max(
                                                    a.dp(40),
                                                    leftMediaH - topSafeForBack - a.dp(44)));
                    configureDetailTitle(
                            Math.min(
                                    spec.detailHeroTitleMaxWidthPx,
                                    Math.max(a.dp(120), leftW - leftPadL - leftPadR)),
                            twoPaneTitleMaxH,
                            false,
                            lastHeroDarkBackdrop,
                            p.isDark,
                            spec.fontScale,
                            reduced);
                } else if (kind == DETAIL_KIND_TABLETOP) {
                    int topH =
                            spec.hingeRectPx != null && spec.hingeRectPx.top > 0
                                    ? spec.hingeRectPx.top
                                    : Math.max(a.dp(180), spec.detailTopMediaPaneHeightPx);
                    int hingeH =
                            spec.hingeRectPx != null && spec.hingeRectPx.height() > 0
                                    ? spec.hingeRectPx.height()
                                    : a.dp(16);
                    int botH = Math.max(a.dp(160), spec.windowHeightPx - topH - hingeH);

                    LinearLayout tabletopCol = a.vertical();
                    tabletopCol.setTag("detail-tabletop-root");

                    // Top Pane strictly above horizontal hinge: clean artwork OR live inlineSlot
                    FrameLayout topMediaPane = new FrameLayout(a);
                    if (playingInline) {
                        inlineSlot.setVisibility(View.VISIBLE);
                        topMediaPane.addView(inlineSlot, new FrameLayout.LayoutParams(-1, -1));
                        rebindLiveInlinePlayer(a, inlineSlot, spec.windowWidthPx, topH, 0);
                    } else {
                        inlineSlot.setVisibility(View.GONE);
                        if (immersiveBackdrop != null) {
                            immersiveBackdrop.setVisibility(View.VISIBLE);
                            immersiveBackdrop.configureAppearance(
                                    MobileImmersiveBackdropView.MODE_TABLETOP_TOP_MEDIA,
                                    MobileImmersiveBackdropView.SCRIM_NONE,
                                    p.isDark,
                                    p.bgCanvas,
                                    reduced);
                            heroStage.addView(
                                    immersiveBackdrop, new FrameLayout.LayoutParams(-1, -1));
                        } else {
                            heroStage.addView(
                                    portraitBackdrop, new FrameLayout.LayoutParams(-1, -1));
                        }
                        topMediaPane.addView(heroStage, new FrameLayout.LayoutParams(-1, -1));
                    }
                    FrameLayout.LayoutParams navLp =
                            new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
                    navLp.setMargins(
                            Math.max(a.dp(16), safeL + a.dp(8)),
                            safeT + a.dp(6),
                            Math.max(a.dp(16), safeR + a.dp(8)),
                            0);
                    topNavRow.setVisibility(playingInline ? View.GONE : View.VISIBLE);
                    topMediaPane.addView(topNavRow, navLp);
                    tabletopCol.addView(topMediaPane, new LinearLayout.LayoutParams(-1, topH));

                    // Empty Horizontal Hinge Spacer
                    View hingeSpacer = new View(a);
                    hingeSpacer.setTag("detail-hinge-spacer");
                    hingeSpacer.setClickable(false);
                    hingeSpacer.setFocusable(false);
                    tabletopCol.addView(hingeSpacer, new LinearLayout.LayoutParams(-1, hingeH));

                    // Bottom Pane strictly below hinge: scrollable Title + CTA + Ratings + Synopsis
                    // +
                    // Routes/Episodes
                    FrameLayout bottomPane = new FrameLayout(a);
                    int botPadL = Math.max(hMargin, safeL + a.dp(12));
                    int botPadR = Math.max(hMargin, safeR + a.dp(12));
                    lowerBody.setBackgroundColor(p.bgCanvas);
                    lowerBody.setPadding(botPadL, a.dp(14), botPadR, safeB + a.dp(28));

                    heroCopyCol.setGravity(
                            spec.detailHeroTitleCentered
                                    ? Gravity.CENTER_HORIZONTAL
                                    : Gravity.LEFT);
                    heroCopyCol.setPadding(0, 0, 0, a.dp(10));
                    pillsRow.setGravity(
                            spec.detailHeroTitleCentered ? Gravity.CENTER : Gravity.LEFT);
                    lowerBody.addView(heroCopyCol, new LinearLayout.LayoutParams(-1, -2));

                    ratingScroll.setVisibility(View.VISIBLE);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                    rLp.bottomMargin = a.dp(12);
                    lowerBody.addView(ratingScroll, rLp);

                    playBtnWrap.setVisibility(playingInline ? View.GONE : View.VISIBLE);
                    lowerBody.addView(playBtnWrap, new LinearLayout.LayoutParams(-1, -2));

                    LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(-1, -2);
                    synLp.topMargin = a.dp(12);
                    lowerBody.addView(synopsisWrap, synLp);

                    if (!loadingDetached[0]) {
                        lowerBody.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
                    }
                    LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(-1, -2);
                    detLp.topMargin = a.dp(14);
                    lowerBody.addView(detailsBody, detLp);

                    secondaryScrollView.addView(lowerBody, new ScrollView.LayoutParams(-1, -2));
                    bottomPane.addView(secondaryScrollView, new FrameLayout.LayoutParams(-1, -1));
                    tabletopCol.addView(bottomPane, new LinearLayout.LayoutParams(-1, botH));

                    root.addView(tabletopCol, new FrameLayout.LayoutParams(-1, -1));
                    a.scroll = secondaryScrollView;

                    lastHeroStageWidthPx = spec.windowWidthPx;
                    lastHeroStageHeightPx = topH;
                    lastHeroCopyBaseLeftPad = botPadL;
                    lastHeroCopyBaseRightPad = botPadR;
                    lastHeroCentered = spec.detailHeroTitleCentered;
                    lastHeroDarkBackdrop = p.isDark;
                    configureDetailTitle(
                            Math.min(
                                    spec.detailHeroTitleMaxWidthPx,
                                    Math.max(a.dp(140), spec.windowWidthPx - botPadL - botPadR)),
                            spec.detailHeroTitleMaxHeightPx,
                            spec.detailHeroTitleCentered,
                            p.isDark,
                            p.isDark,
                            spec.fontScale,
                            reduced);
                } else {
                    // Single-column Portrait, Tablet Portrait Left-Reveal, or Tablet Landscape 16:9
                    boolean wideTablet =
                            kind == DETAIL_KIND_TABLET_LANDSCAPE
                                    || kind == DETAIL_KIND_TABLET_PORTRAIT;
                    boolean centered = !wideTablet && spec.detailHeroTitleCentered;
                    int heroH = Math.max(a.dp(220), spec.detailHeroHeightPx);
                    int padL = Math.max(hMargin, safeL + a.dp(16));
                    int padR = Math.max(hMargin, safeR + a.dp(16));

                    outerStack.addView(inlineSlot, new LinearLayout.LayoutParams(-1, -2));
                    outerStack.addView(stageFrame, new LinearLayout.LayoutParams(-1, 0, 1f));
                    root.addView(outerStack, new FrameLayout.LayoutParams(-1, -1));

                    // Backdrop Layer: on wide tablets, MobileImmersiveBackdropView inside
                    // heroStage owns the full sharp hero backdrop; keep PortraitBackdropView
                    // GONE (still attached for return-transition tag lookup) so its 84x126
                    // box-blurred layer never peeks behind or wastes GPU work.
                    stageFrame.setBackgroundColor(p.bgCanvas);
                    portraitBackdrop.setVisibility(
                            wideTablet && immersiveBackdrop != null ? View.GONE : View.VISIBLE);
                    stageFrame.addView(portraitBackdrop, new FrameLayout.LayoutParams(-1, -1));
                    if (immersiveBackdrop != null) {
                        int initDisp =
                                spec.detailHeroPreferLandscapeArt
                                        ? MobileImmersiveBackdropView.MODE_WIDE_LANDSCAPE_16_9
                                        : MobileImmersiveBackdropView.MODE_FULL_BLEED_PORTRAIT;
                        int initScrim =
                                centered
                                        ? MobileImmersiveBackdropView.SCRIM_BOTTOM_CENTER
                                        : MobileImmersiveBackdropView.SCRIM_LEFT_NARRATIVE;
                        immersiveBackdrop.configureAppearance(
                                initDisp, initScrim, p.isDark, p.bgCanvas, reduced);
                        if (wideTablet) {
                            immersiveBackdrop.setVisibility(View.VISIBLE);
                            heroStage.addView(
                                    immersiveBackdrop, new FrameLayout.LayoutParams(-1, -1));
                        } else {
                            immersiveBackdrop.setVisibility(
                                    playingInline ? View.GONE : View.VISIBLE);
                            stageFrame.addView(
                                    immersiveBackdrop,
                                    new FrameLayout.LayoutParams(
                                            -1, heroH + a.dp(44), Gravity.TOP));
                        }
                    }

                    // Hero Copy Column
                    heroCopyCol.setGravity(centered ? Gravity.CENTER_HORIZONTAL : Gravity.LEFT);
                    heroCopyCol.setPadding(padL, 0, padR, a.dp(wideTablet ? 22 : 24));
                    pillsRow.setGravity(centered ? Gravity.CENTER : Gravity.LEFT);
                    heroStage.addView(
                            heroCopyCol,
                            new FrameLayout.LayoutParams(
                                    -1,
                                    -2,
                                    Gravity.BOTTOM
                                            | (centered
                                                    ? Gravity.CENTER_HORIZONTAL
                                                    : Gravity.LEFT)));

                    // Tablet Landscape 16:9 embeds Play CTA left-aligned in the stage hero when not
                    // playing inline
                    boolean embedPlayInHero =
                            kind == DETAIL_KIND_TABLET_LANDSCAPE && !playingInline;
                    if (embedPlayInHero) {
                        playBtnWrap.setVisibility(View.VISIBLE);
                        LinearLayout.LayoutParams heroPlayLp =
                                new LinearLayout.LayoutParams(
                                        Math.min(
                                                a.dp(340),
                                                Math.max(
                                                        a.dp(200), spec.detailHeroTitleMaxWidthPx)),
                                        -2);
                        heroPlayLp.topMargin = a.dp(14);
                        heroCopyCol.addView(playBtnWrap, heroPlayLp);
                    }

                    // Keep readable line lengths on a wide tablet; under the hero the
                    // metadata and episode browser can share the same vertical viewport.
                    int edgeLeft = padL;
                    int edgeRight = padR;
                    int rawInner = Math.max(0, spec.windowWidthPx - edgeLeft - edgeRight);
                    int extra =
                            wideTablet && !playingInline
                                    ? Math.max(
                                            0,
                                            rawInner
                                                    - a.dp(
                                                            MobileLargeScreenPolicy
                                                                    .DETAIL_CONTENT_MAX_DP))
                                    : 0;
                    int bodyLeft = edgeLeft + extra / 2;
                    int bodyRight = edgeRight + extra - extra / 2;
                    boolean splitBody =
                            wideTablet
                                    && !playingInline
                                    && MobileLargeScreenPolicy.splitDetailContent(
                                            (spec.windowWidthPx - bodyLeft - bodyRight)
                                                    / spec.density,
                                            spec.fontScale);
                    LinearLayout detailMeta = lowerBody;
                    LinearLayout detailEpisodes = lowerBody;
                    if (splitBody) {
                        LinearLayout bodyLanes = a.row();
                        bodyLanes.setTag("detail-tablet-content-columns");
                        bodyLanes.setBaselineAligned(false);
                        bodyLanes.setGravity(Gravity.TOP);
                        detailMeta = a.vertical();
                        detailEpisodes = a.vertical();
                        LinearLayout.LayoutParams metaLp =
                                new LinearLayout.LayoutParams(0, -2, 0.36f);
                        metaLp.rightMargin = a.dp(28);
                        bodyLanes.addView(detailMeta, metaLp);
                        bodyLanes.addView(
                                detailEpisodes, new LinearLayout.LayoutParams(0, -2, 0.64f));
                        lowerBody.addView(bodyLanes, new LinearLayout.LayoutParams(-1, -2));
                    }

                    // Lower Body Surface
                    GradientDrawable lowerSheetBg = new GradientDrawable();
                    lowerSheetBg.setColor(p.bgCanvas);
                    float sheetR = wideTablet ? 0f : a.dp(24);
                    lowerSheetBg.setCornerRadii(
                            new float[] {sheetR, sheetR, sheetR, sheetR, 0f, 0f, 0f, 0f});
                    lowerBody.setBackground(lowerSheetBg);
                    disableClippingCompat(lowerBody);
                    lowerBody.setPadding(
                            bodyLeft, playingInline ? 0 : a.dp(18), bodyRight, safeB + a.dp(40));

                    ratingScroll.setVisibility(playingInline ? View.GONE : View.VISIBLE);
                    LinearLayout.LayoutParams ratingLp = new LinearLayout.LayoutParams(-1, -2);
                    ratingLp.bottomMargin = a.dp(14);
                    detailMeta.addView(ratingScroll, ratingLp);

                    if (!embedPlayInHero) {
                        playBtnWrap.setVisibility(playingInline ? View.GONE : View.VISIBLE);
                        detailMeta.addView(playBtnWrap, new LinearLayout.LayoutParams(-1, -2));
                    }

                    LinearLayout.LayoutParams synLp = new LinearLayout.LayoutParams(-1, -2);
                    synLp.topMargin = a.dp(14);
                    if (!playingInline) {
                        detailMeta.addView(synopsisWrap, synLp);
                    }

                    if (!loadingDetached[0]) {
                        detailEpisodes.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
                    }

                    LinearLayout.LayoutParams detailsLp = new LinearLayout.LayoutParams(-1, -2);
                    detailsLp.topMargin = playingInline || splitBody ? 0 : a.dp(16);
                    detailEpisodes.addView(detailsBody, detailsLp);

                    if (playingInline) {
                        lowerBody.addView(synopsisWrap, synLp);
                    }

                    mainCol.addView(heroStage, new LinearLayout.LayoutParams(-1, heroH));
                    LinearLayout.LayoutParams lowerLp = new LinearLayout.LayoutParams(-1, -2);
                    lowerLp.topMargin = wideTablet ? 0 : -a.dp(16);
                    scrollView.addView(mainCol, new ScrollView.LayoutParams(-1, -2));
                    stageFrame.addView(scrollView, new FrameLayout.LayoutParams(-1, -1));

                    if (playingInline) {
                        inlineSlot.setVisibility(View.VISIBLE);
                        int targetInlineW = spec.windowWidthPx;
                        int targetInlineH =
                                Math.max(
                                        a.dp(180),
                                        Math.min(
                                                Math.round(spec.windowHeightPx * 0.48f),
                                                Math.round(targetInlineW * 9f / 16f) + safeT));
                        rebindLiveInlinePlayer(a, inlineSlot, targetInlineW, targetInlineH, safeT);
                        beforeInlineScroll[0] = Math.max(beforeInlineScroll[0], savedPrimaryY);
                        scrollView.setVisibility(View.GONE);
                        if (inlineSheetRef[0] == null) {
                            inlineSheetRef[0] = new InlineDetailSheet(a, posterTitle);
                        }
                        applyInlineSheetPosture(inlineSheetRef[0], spec);
                        stageFrame.addView(inlineSheetRef[0], new FrameLayout.LayoutParams(-1, -1));
                        inlineSheetRef[0].open(lowerBody, enteringInline && !reduced);
                        if (rebindArtworkAndLogo != null) {
                            rebindArtworkAndLogo.run();
                        }
                        a.scroll = inlineSheetRef[0].contentScroll;
                    } else {
                        inlineSlot.setVisibility(View.GONE);
                        mainCol.addView(lowerBody, lowerLp);
                        scrollView.setVisibility(View.VISIBLE);
                        a.scroll = scrollView;
                    }

                    FrameLayout.LayoutParams topNavLp =
                            new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
                    topNavLp.setMargins(
                            Math.max(a.dp(16), safeL + a.dp(8)),
                            safeT + a.dp(8),
                            Math.max(a.dp(16), safeR + a.dp(8)),
                            0);
                    topNavRow.setVisibility(playingInline ? View.GONE : View.VISIBLE);
                    stageFrame.addView(topNavRow, topNavLp);

                    lastHeroStageWidthPx = spec.windowWidthPx;
                    lastHeroStageHeightPx = heroH;
                    lastHeroCopyBaseLeftPad = padL;
                    lastHeroCopyBaseRightPad = padR;
                    lastHeroCentered = centered;
                    lastHeroDarkBackdrop = true;
                    configureDetailTitle(
                            Math.min(
                                    spec.detailHeroTitleMaxWidthPx,
                                    Math.max(a.dp(140), spec.windowWidthPx - padL - padR)),
                            spec.detailHeroTitleMaxHeightPx,
                            centered,
                            true,
                            p.isDark,
                            spec.fontScale,
                            reduced);
                    syncAmbientRightClearance();
                }
            } finally {
                if (reparentedMpvSurface != null) {
                    if (a.inlinePlayer != null && !isInlinePlayerClosed(a.inlinePlayer)) {
                        a.inlinePlayer.restoreTextureAfterReparent(reparentedMpvSurface);
                    } else {
                        reparentedMpvSurface.releaseIfUnconsumed();
                    }
                }
            }

            if (rebindArtworkAndLogo != null) {
                rebindArtworkAndLogo.run();
            }

            // Smooth Detail <-> Inline Mini-Player transition (GPU RenderNode properties only)
            if (!reduced) {
                if (enteringInline && inlineSlot.getVisibility() == View.VISIBLE) {
                    inlineSlot.animate().cancel();
                    inlineSlot.setAlpha(0f);
                    inlineSlot.setTranslationY(-a.dp(24));
                    inlineSlot.setScaleX(0.965f);
                    inlineSlot.setScaleY(0.965f);
                    inlineSlot
                            .animate()
                            .alpha(1f)
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(300L)
                            .setInterpolator(MotionTokens.createDecelerateInterpolator())
                            .start();
                } else if (exitingInline) {
                    heroStage.animate().cancel();
                    heroStage.setAlpha(0.45f);
                    heroStage.setTranslationY(-a.dp(14));
                    heroStage
                            .animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(260L)
                            .setInterpolator(MotionTokens.createDecelerateInterpolator())
                            .start();

                    lowerBody.animate().cancel();
                    lowerBody.setAlpha(0.65f);
                    lowerBody.setTranslationY(a.dp(20));
                    lowerBody
                            .animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(280L)
                            .setInterpolator(MotionTokens.createDecelerateInterpolator())
                            .start();

                    if (topNavRow.getVisibility() == View.VISIBLE) {
                        topNavRow.animate().cancel();
                        topNavRow.setAlpha(0f);
                        topNavRow.setTranslationY(-a.dp(12));
                        topNavRow
                                .animate()
                                .alpha(1f)
                                .translationY(0f)
                                .setDuration(240L)
                                .setInterpolator(MotionTokens.createDecelerateInterpolator())
                                .start();
                    }
                }
            } else {
                inlineSlot.setAlpha(1f);
                inlineSlot.setTranslationY(0f);
                inlineSlot.setScaleX(1f);
                inlineSlot.setScaleY(1f);
                heroStage.setAlpha(1f);
                heroStage.setTranslationY(0f);
                lowerBody.setAlpha(1f);
                lowerBody.setTranslationY(0f);
                topNavRow.setAlpha(1f);
                topNavRow.setTranslationY(0f);
            }

            // Track and restore active ScrollView position cleanly after layout pass
            final ScrollView targetScroll =
                    (a.scroll instanceof ScrollView) ? (ScrollView) a.scroll : scrollView;
            activeScrollView = targetScroll;
            if (savedScrollY > 0 && targetScroll != null) {
                targetScroll.post(() -> targetScroll.scrollTo(0, savedScrollY));
            }
            if (savedLineX > 0 && lineScrollView instanceof HorizontalScrollView) {
                final HorizontalScrollView hsv = (HorizontalScrollView) lineScrollView;
                hsv.post(() -> hsv.scrollTo(savedLineX, 0));
            }
        }

        private void updateTopChromeTouchTargets(int minTouchPx) {
            if (backBtn != null) {
                ViewGroup.LayoutParams lp = backBtn.getLayoutParams();
                if (lp != null) {
                    lp.width = minTouchPx;
                    lp.height = minTouchPx;
                    backBtn.setLayoutParams(lp);
                }
                backBtn.setMinimumWidth(minTouchPx);
                backBtn.setMinimumHeight(minTouchPx);
            }
            if (sourceTopPill != null) {
                ViewGroup.LayoutParams lp = sourceTopPill.getLayoutParams();
                if (lp != null) {
                    lp.height = minTouchPx;
                    sourceTopPill.setLayoutParams(lp);
                }
                sourceTopPill.setMinimumHeight(minTouchPx);
            }
            if (rightActionPill != null) {
                ViewGroup.LayoutParams lp = rightActionPill.getLayoutParams();
                if (lp != null) {
                    lp.height = minTouchPx;
                    rightActionPill.setLayoutParams(lp);
                }
                rightActionPill.setMinimumHeight(minTouchPx);
            }
            if (downloadTopBtn != null) {
                ViewGroup.LayoutParams lp = downloadTopBtn.getLayoutParams();
                if (lp != null) {
                    lp.width = minTouchPx;
                    lp.height = minTouchPx;
                    downloadTopBtn.setLayoutParams(lp);
                }
                downloadTopBtn.setMinimumWidth(minTouchPx);
                downloadTopBtn.setMinimumHeight(minTouchPx);
            }
            if (favTopBtn != null) {
                ViewGroup.LayoutParams lp = favTopBtn.getLayoutParams();
                if (lp != null) {
                    lp.height = minTouchPx;
                    favTopBtn.setLayoutParams(lp);
                }
                favTopBtn.setMinimumWidth(minTouchPx);
                favTopBtn.setMinimumHeight(minTouchPx);
            }
            if (playBtnWrap != null) {
                View playBtnView = playBtnWrap.findViewWithTag("detail-play");
                if (playBtnView != null) {
                    ViewGroup.LayoutParams lp = playBtnView.getLayoutParams();
                    if (lp != null && lp.height != minTouchPx) {
                        lp.height = minTouchPx;
                        playBtnView.setLayoutParams(lp);
                    }
                    playBtnView.setMinimumHeight(minTouchPx);
                }
            }
        }

        private void configureDetailTitle(
                int maxW,
                int maxH,
                boolean centered,
                boolean darkBackdrop,
                boolean darkTheme,
                float fontScale,
                boolean reducedMotion) {
            lastTitleMaxWidthPx = Math.max(a.dp(120), maxW);
            if (artisticTitleView != null) {
                artisticTitleView.configureLayout(
                        lastTitleMaxWidthPx,
                        Math.max(a.dp(32), maxH),
                        centered,
                        darkBackdrop,
                        darkTheme,
                        fontScale,
                        reducedMotion);
            } else if (titleView != null) {
                titleView.setGravity(centered ? Gravity.CENTER : Gravity.LEFT);
                titleView.setTextColor(darkBackdrop ? Color.WHITE : MobileTheme.of(a).textPrimary);
                if (darkBackdrop) {
                    titleView.setShadowLayer(a.dp(12), 0, a.dp(3), 0xB3000000);
                } else {
                    titleView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
                }
            }
            applyHeroPillsTheme(a, pillsRow, darkBackdrop);
        }
    }

    static volatile boolean userExplicitlySwitchedLine;

    static void resetDetailSelectionState() {
        selectedEpisodeLine = "";
        selectedEpisodeLineId = "";
        selectedEpisodeLineIndex = -1;
        selectedEpisodeIndex = -1;
        userSelectedDetailTarget = false;
        userExplicitlySwitchedLine = false;
        awaitingExplicitReselection = false;
        activeDetailLineIndex = -1;
        activeDetailPage = 0;
        SELECTION_STATES.clear();
    }

    private static boolean isMobileDetailScreen(MainActivity.Screen cur) {
        if (cur == null) return false;
        try {
            return cur.mobileDetail;
        } catch (NoSuchFieldError ignored) {
            return false;
        }
    }

    static boolean wasLineExplicitlyChosenByUser(MainActivity a, Cms.Line line) {
        final MainActivity.Screen cur = a == null ? null : a.current;
        if (cur == null || line == null) return false;
        if (cur.player) return !a.historyFallbackInFlight;
        return wasLineExplicitlyChosenByUser(false, false, isMobileDetailScreen(cur), line);
    }

    static boolean wasLineExplicitlyChosenByUser(
            boolean onPlayerScreen,
            boolean historyFallbackInFlight,
            boolean onMobileDetail,
            Cms.Line line) {
        if (line == null) return false;
        if (onPlayerScreen) return !historyFallbackInFlight;
        if (!onMobileDetail || !userExplicitlySwitchedLine) return false;
        return matchesSelectedEpisodeLine(-1, line);
    }

    private static boolean matchesSelectedEpisodeLine(int lineIndex, Cms.Line line) {
        if (line == null) return false;
        String candId = line.lineId();
        if (!selectedEpisodeLineId.isEmpty() && !candId.isEmpty()) {
            return selectedEpisodeLineId.equals(candId);
        }
        if (lineIndex >= 0 && selectedEpisodeLineIndex >= 0) {
            return selectedEpisodeLineIndex == lineIndex;
        }
        return Objects.equals(line.name, selectedEpisodeLine);
    }

    static int findLineIndexByStableIdentity(
            List<Cms.Line> lines,
            Cms.Line prevActiveLine,
            String prevActiveLineId,
            String prevActiveRawName,
            Cms.Episode prevSelectedEp) {
        if (lines == null || lines.isEmpty()) return -1;
        if (prevActiveLineId != null && !prevActiveLineId.isEmpty()) {
            for (int i = 0; i < lines.size(); i++) {
                Cms.Line cand = lines.get(i);
                if (cand != null && prevActiveLineId.equals(cand.lineId())) {
                    return i;
                }
            }
            // Stable lineId was explicitly known and is no longer present (e.g. line was hidden).
            return -1;
        }
        if (prevActiveLine != null) {
            int refIdx = lines.indexOf(prevActiveLine);
            if (refIdx >= 0) return refIdx;
        }
        if (prevSelectedEp != null) {
            for (int i = 0; i < lines.size(); i++) {
                Cms.Line cand = lines.get(i);
                if (cand != null
                        && cand.episodes != null
                        && cand.episodes.contains(prevSelectedEp)) {
                    return i;
                }
            }
        }
        if (prevActiveRawName != null && !prevActiveRawName.isEmpty()) {
            for (int i = 0; i < lines.size(); i++) {
                Cms.Line cand = lines.get(i);
                if (cand != null && prevActiveRawName.equals(cand.rawName())) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static void openLineManagementSheet(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line targetLineToManage,
            int fallbackLineIndex,
            LinearLayout panel,
            WatchHistory.Entry remembered,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels) {
        final int prevLineIdx = resolveCurrentDetailLineIndex(a, video, fallbackLineIndex);
        final Cms.Line prevActiveLine =
                (video != null
                                && video.lines != null
                                && prevLineIdx >= 0
                                && prevLineIdx < video.lines.size())
                        ? video.lines.get(prevLineIdx)
                        : null;
        final String prevActiveLineId = prevActiveLine != null ? prevActiveLine.lineId() : "";
        final String prevActiveRawName = prevActiveLine != null ? prevActiveLine.rawName() : "";
        final int prevPage = resolveCurrentDetailPageIndex(a, video, prevLineIdx, activeDetailPage);
        final Cms.Episode prevSelectedEp =
                (prevActiveLine != null
                                && prevActiveLine.episodes != null
                                && selectedEpisodeIndex >= 0
                                && selectedEpisodeIndex < prevActiveLine.episodes.size()
                                && matchesSelectedEpisodeLine(prevLineIdx, prevActiveLine))
                        ? prevActiveLine.episodes.get(selectedEpisodeIndex)
                        : null;
        PlaybackLineRules.showManageLineSheet(
                a,
                site,
                video,
                targetLineToManage,
                () ->
                        rebindDetailAfterLineManagement(
                                a,
                                site,
                                video,
                                panel,
                                remembered,
                                discoveredSeasons,
                                discoveredLabels,
                                prevActiveLine,
                                prevActiveLineId,
                                prevActiveRawName,
                                prevLineIdx,
                                prevPage,
                                prevSelectedEp));
    }

    static void rebindDetailAfterLineManagement(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            LinearLayout panel,
            WatchHistory.Entry remembered,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels,
            Cms.Line prevActiveLine,
            String prevActiveLineId,
            String prevActiveRawName,
            int prevFallbackLineIdx,
            int prevPage,
            Cms.Episode prevSelectedEp) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return;
        int reboundIdx =
                findLineIndexByStableIdentity(
                        video.lines,
                        prevActiveLine,
                        prevActiveLineId,
                        prevActiveRawName,
                        prevSelectedEp);
        int targetLineIdx;
        int targetPage;
        if (reboundIdx >= 0) {
            targetLineIdx = reboundIdx;
            Cms.Line reboundLine = video.lines.get(reboundIdx);
            if (userSelectedDetailTarget) {
                selectedEpisodeLine = reboundLine.name == null ? "" : reboundLine.name;
                selectedEpisodeLineId = reboundLine.lineId();
                selectedEpisodeLineIndex = reboundIdx;
                if (prevSelectedEp != null && reboundLine.episodes != null) {
                    int epPos = reboundLine.episodes.indexOf(prevSelectedEp);
                    if (epPos >= 0) {
                        selectedEpisodeIndex = epPos;
                    }
                }
            }
            targetPage =
                    EpisodeSelection.boundPage(
                            prevPage,
                            reboundLine.episodes != null ? reboundLine.episodes.size() : 0);
        } else {
            // The previously active line itself was hidden/removed: never transfer its selection
            // onto a remaining line, nor silently fall back to another line's history or Ep 1.
            // Keep the screen awaiting explicit user re-selection until they pick a line/episode.
            resetDetailSelectionState();
            awaitingExplicitReselection = true;
            if (a != null) a.resumeAt = 0;
            targetLineIdx = Math.max(0, Math.min(prevFallbackLineIdx, video.lines.size() - 1));
            Cms.Line fallbackLine = video.lines.get(targetLineIdx);
            targetPage =
                    EpisodeSelection.boundPage(
                            0,
                            fallbackLine != null && fallbackLine.episodes != null
                                    ? fallbackLine.episodes.size()
                                    : 0);
        }
        panel.removeAllViews();
        renderMobileEpisodes(
                a,
                site,
                video,
                targetLineIdx,
                targetPage,
                panel,
                remembered,
                discoveredSeasons,
                discoveredLabels);
    }

    static int resolveCurrentDetailLineIndex(MainActivity a, Cms.Video video, int fallbackLineIdx) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return 0;
        int n = video.lines.size();
        if (activeDetailLineIndex >= 0 && activeDetailLineIndex < n) {
            return activeDetailLineIndex;
        }
        if (a != null
                && a.current != null
                && a.current.selection != null
                && a.current.selection.selected
                && a.current.selection.line != null) {
            for (int i = 0; i < n; i++) {
                Cms.Line cand = video.lines.get(i);
                if (cand != null && Objects.equals(cand.name, a.current.selection.line)) {
                    return i;
                }
            }
        }
        return Math.max(0, Math.min(fallbackLineIdx, n - 1));
    }

    static int resolveCurrentDetailPageIndex(
            MainActivity a, Cms.Video video, int lineIndex, int fallbackPageIdx) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return 0;
        int safeLine = Math.max(0, Math.min(lineIndex, video.lines.size() - 1));
        Cms.Line line = video.lines.get(safeLine);
        int epCount = line != null && line.episodes != null ? line.episodes.size() : 0;
        int candidatePage = activeDetailLineIndex >= 0 ? activeDetailPage : fallbackPageIdx;
        if (activeDetailLineIndex < 0
                && a != null
                && a.current != null
                && a.current.selection != null
                && a.current.selection.selected) {
            candidatePage = a.current.selection.page;
        }
        return EpisodeSelection.boundPage(candidatePage, epCount);
    }

    private static final WeakHashMap<View, EpisodeSelectionState> SELECTION_STATES =
            new WeakHashMap<>();

    /** Pure-JVM policy: every newly opened video defaults cleanly to ascending (正序) order. */
    static boolean defaultEpisodeDescending() {
        return false;
    }

    /**
     * Pure-JVM policy: resolves initial highlighted &amp; scrolled episode index on open — locates
     * the last watched episode when watch history exists, otherwise defaults to Episode 1 (0).
     */
    static int resolveInitialEpisodeIndex(
            List<Cms.Episode> episodes, String rememberedEpisodeName) {
        if (episodes == null || episodes.isEmpty()) return 0;
        if (rememberedEpisodeName != null && !rememberedEpisodeName.isEmpty()) {
            for (int i = 0; i < episodes.size(); i++) {
                Cms.Episode ep = episodes.get(i);
                if (ep != null && rememberedEpisodeName.equals(ep.name)) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static final class EpisodeCardHolder {
        final java.lang.ref.WeakReference<View> cardViewRef;
        final java.lang.ref.WeakReference<LinearLayout> ePillRef;
        final java.lang.ref.WeakReference<MobileIcons.IconView> playIconRef;
        final java.lang.ref.WeakReference<TextView> epTagTvRef;
        final java.lang.ref.WeakReference<View> activeRingRef;
        final java.lang.ref.WeakReference<TextView> subMetaTvRef;
        final java.lang.ref.WeakReference<TextView> headlineTvRef;
        final java.lang.ref.WeakReference<TextView> overviewTvRef;
        final int episodeNumber;
        final int displayPos;
        final boolean multiEpisode;
        final String rawEpName;
        final String yearPrefix;
        final String specBadge;
        final String fallbackHeadline;

        EpisodeCardHolder(
                View cardView,
                LinearLayout ePill,
                MobileIcons.IconView playIcon,
                TextView epTagTv,
                View activeRing,
                TextView subMetaTv,
                TextView headlineTv,
                TextView overviewTv,
                int episodeNumber,
                int displayPos,
                boolean multiEpisode,
                String rawEpName,
                String yearPrefix,
                String specBadge,
                String fallbackHeadline) {
            this.cardViewRef = new java.lang.ref.WeakReference<>(cardView);
            this.ePillRef = new java.lang.ref.WeakReference<>(ePill);
            this.playIconRef = new java.lang.ref.WeakReference<>(playIcon);
            this.epTagTvRef = new java.lang.ref.WeakReference<>(epTagTv);
            this.activeRingRef = new java.lang.ref.WeakReference<>(activeRing);
            this.subMetaTvRef = new java.lang.ref.WeakReference<>(subMetaTv);
            this.headlineTvRef = new java.lang.ref.WeakReference<>(headlineTv);
            this.overviewTvRef = new java.lang.ref.WeakReference<>(overviewTv);
            this.episodeNumber = episodeNumber;
            this.displayPos = displayPos;
            this.multiEpisode = multiEpisode;
            this.rawEpName = rawEpName == null ? "" : rawEpName;
            this.yearPrefix = yearPrefix == null ? "" : yearPrefix;
            this.specBadge = specBadge;
            this.fallbackHeadline = fallbackHeadline == null ? "" : fallbackHeadline;
        }

        void bindMetadata(
                MainActivity a,
                String workTitle,
                Map<Integer, TmdbService.EpisodeStill> episodes,
                org.json.JSONObject boundWork) {
            TextView subMetaTv = subMetaTvRef.get();
            TextView headlineTv = headlineTvRef.get();
            TextView overviewTv = overviewTvRef.get();
            TmdbService.EpisodeStill tmdbEp =
                    (episodeNumber > 0 && episodes != null) ? episodes.get(episodeNumber) : null;
            String subMeta =
                    formatEpisodeCardSubMeta(
                            yearPrefix, displayPos, episodeNumber, multiEpisode, specBadge, tmdbEp);
            if (subMetaTv != null && !subMeta.contentEquals(subMetaTv.getText())) {
                subMetaTv.setText(subMeta);
            }
            String headline =
                    resolveEpisodeDisplayTitle(
                            episodeNumber,
                            fallbackHeadline,
                            multiEpisode,
                            episodes,
                            boundWork,
                            workTitle,
                            rawEpName);
            if (headlineTv != null && !headline.contentEquals(headlineTv.getText())) {
                headlineTv.setText(headline);
            }
            if (overviewTv != null) {
                String overview =
                        resolveEpisodeDisplayOverview(
                                episodeNumber, episodes, boundWork, workTitle, rawEpName);
                if (!overview.isEmpty()) {
                    overviewTv.setText(overview);
                    overviewTv.setVisibility(View.VISIBLE);
                    final String sheetTitle =
                            multiEpisode
                                    ? ("第 "
                                            + (episodeNumber > 0 ? episodeNumber : displayPos)
                                            + " 集"
                                            + (!headline.isEmpty() && !headline.startsWith("第")
                                                    ? (" · " + headline)
                                                    : ""))
                                    : headline;
                    final String sheetSub = subMeta;
                    final String fullOverview = overview;
                    final java.lang.ref.WeakReference<View> playTriggerRef = cardViewRef;
                    overviewTv.setOnClickListener(
                            v -> {
                                android.content.Context ctx = v.getContext();
                                if (!(ctx instanceof MainActivity)) return;
                                showEpisodeSynopsisSheet(
                                        (MainActivity) ctx,
                                        sheetTitle,
                                        sheetSub,
                                        fullOverview,
                                        () -> {
                                            View cardV = playTriggerRef.get();
                                            if (cardV != null) cardV.performClick();
                                        });
                            });
                } else {
                    overviewTv.setText("");
                    overviewTv.setVisibility(View.GONE);
                    overviewTv.setOnClickListener(null);
                }
            }
        }
    }

    private static final class EpisodeSelectionState {
        final String lineName;
        final String lineId;
        final int lineIndex;
        final int page;
        final boolean descending;
        final Cms.Site site;
        final Cms.Video video;
        final java.lang.ref.WeakReference<LinearLayout> panelRef;
        final WatchHistory.Entry remembered;
        final java.util.Map<Integer, Cms.Video> discoveredSeasons;
        final java.util.Map<Integer, String> discoveredLabels;
        final boolean aiUnlocked;
        final int storedCleanMode;
        final Map<Integer, java.lang.ref.WeakReference<TextView>> numPills = new HashMap<>();
        final Map<Integer, EpisodeCardHolder> cards = new HashMap<>();
        java.lang.ref.WeakReference<HorizontalScrollView> numScrollRef;
        java.lang.ref.WeakReference<HorizontalScrollView> cardScrollRef;

        EpisodeSelectionState(
                String lineName,
                String lineId,
                int lineIndex,
                int page,
                boolean descending,
                Cms.Site site,
                Cms.Video video,
                LinearLayout panel,
                WatchHistory.Entry remembered,
                java.util.Map<Integer, Cms.Video> discoveredSeasons,
                java.util.Map<Integer, String> discoveredLabels,
                boolean aiUnlocked,
                int storedCleanMode) {
            this.lineName = lineName == null ? "" : lineName;
            this.lineId = lineId == null ? "" : lineId;
            this.lineIndex = lineIndex;
            this.page = page;
            this.descending = descending;
            this.site = site;
            this.video = video;
            this.panelRef = panel == null ? null : new java.lang.ref.WeakReference<>(panel);
            this.remembered = remembered;
            this.discoveredSeasons = discoveredSeasons;
            this.discoveredLabels = discoveredLabels;
            this.aiUnlocked = aiUnlocked;
            this.storedCleanMode = storedCleanMode;
        }

        boolean matchesLine(String targetLineId, String targetLineName) {
            if (targetLineId != null && !targetLineId.isEmpty() && !lineId.isEmpty()) {
                return targetLineId.equals(lineId);
            }
            return targetLineName != null && targetLineName.equals(lineName);
        }

        boolean containsEpisode(int epIdx) {
            return numPills.containsKey(epIdx) || cards.containsKey(epIdx);
        }

        void setNumScroll(HorizontalScrollView sv) {
            this.numScrollRef = sv == null ? null : new java.lang.ref.WeakReference<>(sv);
        }

        void setCardScroll(HorizontalScrollView sv) {
            this.cardScrollRef = sv == null ? null : new java.lang.ref.WeakReference<>(sv);
        }

        void putNumPill(int idx, TextView pill) {
            if (pill != null) {
                numPills.put(idx, new java.lang.ref.WeakReference<>(pill));
            }
        }

        void scrollToEpisode(final int epIdx, final boolean smooth) {
            final HorizontalScrollView numScroll = numScrollRef == null ? null : numScrollRef.get();
            if (numScroll != null) {
                java.lang.ref.WeakReference<TextView> pillRef = numPills.get(epIdx);
                final View pill = pillRef == null ? null : pillRef.get();
                if (pill != null) {
                    numScroll.post(
                            () -> {
                                int targetX =
                                        Math.max(
                                                0,
                                                pill.getLeft()
                                                        - (numScroll.getWidth() - pill.getWidth())
                                                                / 2);
                                if (smooth) numScroll.smoothScrollTo(targetX, 0);
                                else numScroll.scrollTo(targetX, 0);
                            });
                }
            }
            final HorizontalScrollView cardScroll =
                    cardScrollRef == null ? null : cardScrollRef.get();
            if (cardScroll != null) {
                final EpisodeCardHolder holder = cards.get(epIdx);
                final View cardV = holder == null ? null : holder.cardViewRef.get();
                if (cardV != null) {
                    cardScroll.post(
                            () -> {
                                int targetX =
                                        Math.max(0, cardV.getLeft() - cardScroll.getPaddingLeft());
                                if (smooth) cardScroll.smoothScrollTo(targetX, 0);
                                else cardScroll.scrollTo(targetX, 0);
                            });
                }
            }
        }

        void applySelection(MainActivity a, int activeIdx) {
            MobileTheme.Palette p = MobileTheme.of(a);
            for (Map.Entry<Integer, java.lang.ref.WeakReference<TextView>> entry :
                    numPills.entrySet()) {
                boolean sel = entry.getKey() == activeIdx;
                TextView pill = entry.getValue() == null ? null : entry.getValue().get();
                if (pill == null) continue;
                pill.setTextColor(sel ? p.accentOnFill : p.textPrimary);
                pill.setBackground(
                        MobileTheme.insetControl(
                                a,
                                sel
                                        ? MobileTheme.accentPillBg(a, 12f)
                                        : MobileTheme.tonalPillBg(a, false, 12f),
                                3,
                                4));
                pill.setPadding(a.dp(8), 0, a.dp(8), 0);
                if (sel) {
                    MobileMotion.popBounce(pill);
                }
            }
            for (Map.Entry<Integer, EpisodeCardHolder> entry : cards.entrySet()) {
                boolean sel = entry.getKey() == activeIdx;
                EpisodeCardHolder h = entry.getValue();
                if (h == null) continue;
                LinearLayout ePill = h.ePillRef.get();
                MobileIcons.IconView playIcon = h.playIconRef.get();
                TextView epTagTv = h.epTagTvRef.get();
                View activeRing = h.activeRingRef.get();
                TextView headlineTv = h.headlineTvRef.get();
                if (ePill != null) {
                    ePill.setBackground(sel ? MobileTheme.accentPillBg(a, 6) : a.bg(0xB00A0B0E, 6));
                }
                if (playIcon != null) playIcon.setTint(sel ? p.accentOnFill : Color.WHITE);
                if (epTagTv != null) epTagTv.setTextColor(sel ? p.accentOnFill : Color.WHITE);
                if (activeRing != null) activeRing.setVisibility(sel ? View.VISIBLE : View.GONE);
                if (headlineTv != null) headlineTv.setTextColor(sel ? p.accent : p.textPrimary);
            }
        }
    }

    static int resolveEpisodeIndexInLine(Cms.Line line, Cms.Episode ep) {
        if (line == null || ep == null || line.episodes == null || line.episodes.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < line.episodes.size(); i++) {
            if (line.episodes.get(i) == ep) return i;
        }
        String targetUrl = ep.url == null ? "" : ep.url.trim();
        String targetName = ep.name == null ? "" : ep.name.trim();
        if (!targetUrl.isEmpty()) {
            for (int i = 0; i < line.episodes.size(); i++) {
                Cms.Episode cand = line.episodes.get(i);
                if (cand == null) continue;
                String candUrl = cand.url == null ? "" : cand.url.trim();
                String candName = cand.name == null ? "" : cand.name.trim();
                if (targetUrl.equals(candUrl) && targetName.equals(candName)) {
                    return i;
                }
            }
            for (int i = 0; i < line.episodes.size(); i++) {
                Cms.Episode cand = line.episodes.get(i);
                if (cand == null) continue;
                String candUrl = cand.url == null ? "" : cand.url.trim();
                if (targetUrl.equals(candUrl)) {
                    return i;
                }
            }
        }
        if (!targetName.isEmpty()) {
            for (int i = 0; i < line.episodes.size(); i++) {
                Cms.Episode cand = line.episodes.get(i);
                if (cand == null) continue;
                String candUrl = cand.url == null ? "" : cand.url.trim();
                // Never fall back to name-only matching when both episodes carry distinct URLs
                // (prevents cross-video matching on generic names like "第2集").
                if (!targetUrl.isEmpty() && !candUrl.isEmpty()) continue;
                if (targetName.equals(cand.name == null ? "" : cand.name.trim())) {
                    return i;
                }
            }
        }
        return -1;
    }

    static int findLineIndexInVideo(Cms.Video video, Cms.Line line, Cms.Episode ep) {
        if (video == null || video.lines == null || line == null) return -1;
        for (int i = 0; i < video.lines.size(); i++) {
            if (video.lines.get(i) == line) return i;
        }
        if (ep == null) return -1;
        String targetLineId = line.lineId();
        String targetUrl = ep.url == null ? "" : ep.url.trim();
        if (targetLineId != null && !targetLineId.isEmpty()) {
            for (int i = 0; i < video.lines.size(); i++) {
                Cms.Line cand = video.lines.get(i);
                if (cand == null || !targetLineId.equals(cand.lineId())) continue;
                if (cand.episodes == null) continue;
                for (int j = 0; j < cand.episodes.size(); j++) {
                    Cms.Episode candEp = cand.episodes.get(j);
                    if (candEp == null) continue;
                    if (candEp == ep) return i;
                    String candUrl = candEp.url == null ? "" : candEp.url.trim();
                    if (!targetUrl.isEmpty() && targetUrl.equals(candUrl)) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    /**
     * Synchronizes the detail screen's episode strip highlight, page, line strip, scroll position,
     * primary play button action/label, and download button whenever playback switches or
     * auto-advances to another episode (#301).
     */
    static void syncActiveEpisodeHighlight(MainActivity a, Cms.Line line, Cms.Episode ep) {
        if (line == null || ep == null) return;
        final int epIdx = resolveEpisodeIndexInLine(line, ep);
        if (epIdx < 0) return;
        final String lineName = line.name == null ? "" : line.name;
        final String lineId = line.lineId();
        if (a == null) {
            awaitingExplicitReselection = false;
            userSelectedDetailTarget = true;
            selectedEpisodeLine = lineName;
            selectedEpisodeLineId = lineId;
            selectedEpisodeIndex = epIdx;
            return;
        }
        if (a.isFinishing()) return;
        Runnable applyUi =
                () -> {
                    if (a.isFinishing() || a.isDestroyed()) return;
                    View bodyHost =
                            a.root == null ? null : a.root.findViewWithTag("detail-episodes-body");
                    EpisodeSelectionState state =
                            bodyHost == null ? null : SELECTION_STATES.get(bodyHost);
                    if (state != null && state.video != null) {
                        int lineIdx = findLineIndexInVideo(state.video, line, ep);
                        if (lineIdx < 0) {
                            // Another video's detail page is currently visible (e.g. background
                            // floating mini player auto-advanced); do not hijack its state.
                            return;
                        }
                        Cms.Line targetLine = state.video.lines.get(lineIdx);
                        int targetEpIdx = resolveEpisodeIndexInLine(targetLine, ep);
                        if (targetEpIdx < 0) targetEpIdx = epIdx;
                        Cms.Episode targetEp =
                                targetEpIdx >= 0 && targetEpIdx < targetLine.episodes.size()
                                        ? targetLine.episodes.get(targetEpIdx)
                                        : ep;
                        awaitingExplicitReselection = false;
                        userSelectedDetailTarget = true;
                        selectedEpisodeLine = targetLine.name == null ? "" : targetLine.name;
                        selectedEpisodeLineId = targetLine.lineId();
                        selectedEpisodeLineIndex = lineIdx;
                        selectedEpisodeIndex = targetEpIdx;
                        activeDetailLineIndex = lineIdx;

                        int total = targetLine.episodes.size();
                        int visIdx =
                                activeVideoDescending ? (total - 1 - targetEpIdx) : targetEpIdx;
                        int targetPage = total > 0 ? Math.max(0, visIdx / 50) : 0;
                        activeDetailPage = targetPage;

                        boolean sameRenderedLine =
                                state.lineIndex == lineIdx
                                        && state.matchesLine(
                                                selectedEpisodeLineId, selectedEpisodeLine);
                        if (sameRenderedLine && state.containsEpisode(targetEpIdx)) {
                            state.applySelection(a, targetEpIdx);
                            state.scrollToEpisode(targetEpIdx, true);
                            View playBtnView = a.root.findViewWithTag("detail-play");
                            if (playBtnView instanceof Button) {
                                PrimaryPlayAction pickedAction =
                                        resolvePrimaryPlayAction(
                                                state.video,
                                                lineIdx,
                                                state.remembered,
                                                true,
                                                targetLine,
                                                targetEpIdx,
                                                state.aiUnlocked,
                                                state.storedCleanMode);
                                bindPrimaryPlayButton(
                                        a,
                                        state.site,
                                        state.video,
                                        (Button) playBtnView,
                                        pickedAction);
                            }
                            bindTopDownloadButton(
                                    a,
                                    state.site,
                                    state.video,
                                    targetLine,
                                    targetEp,
                                    targetEpIdx,
                                    true);
                        } else {
                            LinearLayout panel =
                                    state.panelRef == null ? null : state.panelRef.get();
                            if (panel != null && UiCompat.isAttached(panel)) {
                                renderMobileEpisodes(
                                        a,
                                        state.site,
                                        state.video,
                                        lineIdx,
                                        targetPage,
                                        panel,
                                        state.remembered,
                                        state.discoveredSeasons,
                                        state.discoveredLabels);
                                View nextBody = a.root.findViewWithTag("detail-episodes-body");
                                EpisodeSelectionState nextState =
                                        nextBody == null ? null : SELECTION_STATES.get(nextBody);
                                if (nextState != null) {
                                    nextState.scrollToEpisode(targetEpIdx, true);
                                }
                            }
                        }
                        return;
                    }
                    awaitingExplicitReselection = false;
                    userSelectedDetailTarget = true;
                    selectedEpisodeLine = lineName;
                    selectedEpisodeLineId = lineId;
                    selectedEpisodeIndex = epIdx;
                };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            applyUi.run();
        } else {
            a.ui.post(applyUi);
        }
    }

    private static void refreshSelectedEpisodeHighlight(
            MainActivity a, String lineId, String lineName, int activeIdx) {
        refreshSelectedEpisodeHighlight(a, lineId, lineName, activeIdx, false);
    }

    private static void refreshSelectedEpisodeHighlight(
            MainActivity a, String lineId, String lineName, int activeIdx, boolean scrollIntoView) {
        if (a == null || a.root == null) return;
        View bodyHost = a.root.findViewWithTag("detail-episodes-body");
        if (bodyHost == null) return;
        EpisodeSelectionState state = SELECTION_STATES.get(bodyHost);
        if (state != null && state.matchesLine(lineId, lineName)) {
            state.applySelection(a, activeIdx);
            if (scrollIntoView) {
                state.scrollToEpisode(activeIdx, true);
            }
        }
    }

    /** Pure-JVM progressive-disclosure policy: hide sort & all-episodes grid on 1-episode titles. */
    static boolean shouldShowMultiEpisodeTools(int episodeCount) {
        return episodeCount > 1;
    }

    static final String RESELECT_BUTTON_TEXT = "原线路已变更 · 请重选";
    static final String RESELECT_TOAST_TEXT = "上次的线路或集数已变更，请在下方重新选择线路或剧集";

    /**
     * Resolved primary play button state on {@link MobileDetailScreen}. When watch history exists
     * for the current title on the same site, {@link HistoryResumeMatcher#matchEpisode} returns
     * {@code null} (e.g. original Quark drive vanished and only Baidu remains), and the user has
     * not explicitly chosen a replacement line/episode yet, {@code requiresReselection} is {@code
     * true} so the primary button prompts re-selection instead of silently playing a default
     * episode on another drive.
     */
    static final class PrimaryPlayAction {
        final boolean requiresReselection;
        final String buttonLabel;
        final Cms.Line line;
        final Cms.Episode episode;
        final int episodeIndex;
        final int resumePositionMs;

        PrimaryPlayAction(
                boolean requiresReselection,
                String buttonLabel,
                Cms.Line line,
                Cms.Episode episode,
                int episodeIndex,
                int resumePositionMs) {
            this.requiresReselection = requiresReselection;
            this.buttonLabel = buttonLabel;
            this.line = line;
            this.episode = episode;
            this.episodeIndex = episodeIndex;
            this.resumePositionMs = resumePositionMs;
        }
    }

    static PrimaryPlayAction resolvePrimaryPlayAction(
            Cms.Video video,
            int preferredLineIndex,
            WatchHistory.Entry remembered,
            boolean userSelected,
            Cms.Line userSelectedLine,
            int userSelectedEpIndex,
            boolean aiUnlocked,
            int storedCleanMode) {
        return resolvePrimaryPlayAction(
                video,
                preferredLineIndex,
                remembered,
                userSelected,
                userSelectedLine,
                userSelectedEpIndex,
                false,
                aiUnlocked,
                storedCleanMode);
    }

    static PrimaryPlayAction resolvePrimaryPlayAction(
            Cms.Video video,
            int preferredLineIndex,
            WatchHistory.Entry remembered,
            boolean userSelected,
            Cms.Line userSelectedLine,
            int userSelectedEpIndex,
            boolean awaitingReselection,
            boolean aiUnlocked,
            int storedCleanMode) {
        if (video == null || video.lines == null || video.lines.isEmpty()) {
            return new PrimaryPlayAction(true, RESELECT_BUTTON_TEXT, null, null, -1, 0);
        }
        if (userSelected
                && userSelectedLine != null
                && userSelectedLine.episodes != null
                && !userSelectedLine.episodes.isEmpty()) {
            int epIdx =
                    Math.max(
                            0, Math.min(userSelectedEpIndex, userSelectedLine.episodes.size() - 1));
            Cms.Episode ep = userSelectedLine.episodes.get(epIdx);
            int resumePos =
                    remembered != null
                            ? HistoryResumeMatcher.resolveResumePositionMs(
                                    userSelectedLine, ep, epIdx, remembered)
                            : 0;
            String label =
                    formatPlayEpisodeLabel(
                            ep == null ? "" : ep.name, epIdx + 1, aiUnlocked, storedCleanMode);
            return new PrimaryPlayAction(false, label, userSelectedLine, ep, epIdx, resumePos);
        }
        if (awaitingReselection) {
            return new PrimaryPlayAction(true, RESELECT_BUTTON_TEXT, null, null, -1, 0);
        }
        if (remembered != null) {
            HistoryResumeMatcher.EpisodeMatch matched =
                    HistoryResumeMatcher.matchEpisode(video, remembered);
            if (matched == null || matched.line == null || matched.episode == null) {
                return new PrimaryPlayAction(true, RESELECT_BUTTON_TEXT, null, null, -1, 0);
            }
            int epIdx =
                    matched.line.episodes != null
                            ? matched.line.episodes.indexOf(matched.episode)
                            : -1;
            int safeIdx = Math.max(0, epIdx);
            int resumePos =
                    HistoryResumeMatcher.resolveResumePositionMs(
                            matched.line, matched.episode, epIdx, remembered);
            String label =
                    formatPlayEpisodeLabel(
                            matched.episode.name, safeIdx + 1, aiUnlocked, storedCleanMode);
            return new PrimaryPlayAction(
                    false, label, matched.line, matched.episode, safeIdx, resumePos);
        }
        int safeLineIdx = Math.max(0, Math.min(preferredLineIndex, video.lines.size() - 1));
        Cms.Line defLine = video.lines.get(safeLineIdx);
        if (defLine == null || defLine.episodes == null || defLine.episodes.isEmpty()) {
            return new PrimaryPlayAction(true, RESELECT_BUTTON_TEXT, null, null, -1, 0);
        }
        Cms.Episode defEp = defLine.episodes.get(0);
        String label =
                formatPlayEpisodeLabel(
                        defEp == null ? "" : defEp.name, 1, aiUnlocked, storedCleanMode);
        return new PrimaryPlayAction(false, label, defLine, defEp, 0, 0);
    }

    static PrimaryPlayAction resolveCrossSourcePlayAction(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            int preferredLineIndex,
            WatchHistory.Entry remembered,
            boolean userSelected,
            Cms.Line userSelectedLine,
            int userSelectedEpIndex,
            boolean awaitingReselection,
            boolean aiUnlocked,
            int storedCleanMode) {
        if (video == null || video.lines == null || video.lines.isEmpty()) {
            return new PrimaryPlayAction(true, RESELECT_BUTTON_TEXT, null, null, -1, 0);
        }
        if (userSelected
                && userSelectedLine != null
                && userSelectedLine.episodes != null
                && !userSelectedLine.episodes.isEmpty()) {
            HistoryResumeMatcher.EpisodeMatch lineMatch =
                    remembered != null
                            ? HistoryResumeMatcher.matchEpisodeOnSpecificLine(
                                    video, userSelectedLine, remembered, true)
                            : null;
            if (userSelectedEpIndex >= 0) {
                int epIdx = Math.min(userSelectedEpIndex, userSelectedLine.episodes.size() - 1);
                Cms.Episode ep = userSelectedLine.episodes.get(epIdx);
                int resumePos =
                        (lineMatch != null && lineMatch.episode == ep && remembered != null)
                                ? HistoryResumeMatcher.resolveFailoverResumePositionMs(
                                        lineMatch, remembered)
                                : 0;
                String label =
                        formatPlayEpisodeLabel(
                                ep == null ? "" : ep.name, epIdx + 1, aiUnlocked, storedCleanMode);
                return new PrimaryPlayAction(false, label, userSelectedLine, ep, epIdx, resumePos);
            }
            if (lineMatch != null && lineMatch.episode != null) {
                int epIdx = Math.max(0, userSelectedLine.episodes.indexOf(lineMatch.episode));
                int resumePos =
                        HistoryResumeMatcher.resolveFailoverResumePositionMs(lineMatch, remembered);
                String label =
                        formatPlayEpisodeLabel(
                                lineMatch.episode.name, epIdx + 1, aiUnlocked, storedCleanMode);
                return new PrimaryPlayAction(
                        false, label, userSelectedLine, lineMatch.episode, epIdx, resumePos);
            }
            Cms.Episode firstEp = userSelectedLine.episodes.get(0);
            String label =
                    formatPlayEpisodeLabel(
                            firstEp == null ? "" : firstEp.name, 1, aiUnlocked, storedCleanMode);
            return new PrimaryPlayAction(false, label, userSelectedLine, firstEp, 0, 0);
        }
        if (awaitingReselection) {
            return new PrimaryPlayAction(true, RESELECT_BUTTON_TEXT, null, null, -1, 0);
        }
        if (remembered != null) {
            Cms.Video playableOnly =
                    MobileDetailRoutePicker.filterPlayableLinesView(a, site, video);
            Cms.Video targetPool =
                    (playableOnly != null && !playableOnly.lines.isEmpty()) ? playableOnly : video;
            HistoryResumeMatcher.EpisodeMatch failoverMatch =
                    HistoryResumeMatcher.matchEpisodeForFailover(targetPool, remembered);
            if (failoverMatch != null
                    && failoverMatch.line != null
                    && failoverMatch.episode != null) {
                int epIdx =
                        failoverMatch.line.episodes != null
                                ? Math.max(
                                        0,
                                        failoverMatch.line.episodes.indexOf(failoverMatch.episode))
                                : 0;
                int resumePos =
                        HistoryResumeMatcher.resolveFailoverResumePositionMs(
                                failoverMatch, remembered);
                String label =
                        formatPlayEpisodeLabel(
                                failoverMatch.episode.name, epIdx + 1, aiUnlocked, storedCleanMode);
                return new PrimaryPlayAction(
                        false, label, failoverMatch.line, failoverMatch.episode, epIdx, resumePos);
            }
        }
        return resolvePrimaryPlayAction(
                video,
                preferredLineIndex,
                null,
                false,
                null,
                -1,
                false,
                aiUnlocked,
                storedCleanMode);
    }

    private static CharSequence buildPlayButtonLabel(
            MainActivity a, int iconColor, String episodeLabel) {
        SpannableStringBuilder ssb = new SpannableStringBuilder("  播放 · " + episodeLabel);
        MobileIcons.IconDrawable playIcon =
                MobileIcons.drawable(a, MobileIcons.IC_PLAY, 14f, iconColor);
        ssb.setSpan(
                new ImageSpan(playIcon, ImageSpan.ALIGN_BASELINE),
                0,
                1,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ssb;
    }

    private static CharSequence buildReselectButtonLabel(
            MainActivity a, int iconColor, String label) {
        SpannableStringBuilder ssb = new SpannableStringBuilder("  " + label);
        MobileIcons.IconDrawable switchIcon =
                MobileIcons.drawable(a, MobileIcons.IC_SWITCH_SOURCE, 14f, iconColor);
        ssb.setSpan(
                new ImageSpan(switchIcon, ImageSpan.ALIGN_BASELINE),
                0,
                1,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ssb;
    }

    private static void promptReselectLineOrEpisode(MainActivity a) {
        if (a == null) return;
        a.resumeAt = 0;
        a.toast(RESELECT_TOAST_TEXT);
        if (a.scroll instanceof ScrollView && a.root != null) {
            View epPanel = a.root.findViewWithTag("detail-episodes");
            if (epPanel != null && epPanel.getTop() > 0) {
                ((ScrollView) a.scroll).smoothScrollTo(0, epPanel.getTop());
            }
        }
    }

    private static void bindTopDownloadButton(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode targetEpisode,
            int targetEpisodeIndex,
            boolean preselectDefault) {
        if (a == null || a.root == null || line == null) return;
        View topDownView = a.root.findViewWithTag("episodes-download");
        if (topDownView == null) return;
        final String safeName =
                targetEpisode != null && targetEpisode.name != null ? targetEpisode.name : "";
        topDownView.setOnClickListener(
                v ->
                        MobileDownloads.pick(
                                a,
                                site,
                                video,
                                line,
                                targetEpisode,
                                targetEpisodeIndex,
                                safeName,
                                preselectDefault));
    }

    private static void bindPrimaryPlayButton(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Button playBtn,
            PrimaryPlayAction action) {
        bindPrimaryPlayButton(a, site, video, playBtn, action, false);
    }

    private static void bindPrimaryPlayButton(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Button playBtn,
            PrimaryPlayAction action,
            boolean fromCrossSource) {
        MobileTheme.Palette p = MobileTheme.of(a);
        if (action == null
                || action.requiresReselection
                || action.line == null
                || action.episode == null) {
            if (a != null) a.resumeAt = 0;
            String label =
                    action != null && action.buttonLabel != null && !action.buttonLabel.isEmpty()
                            ? action.buttonLabel
                            : RESELECT_BUTTON_TEXT;
            playBtn.setText(buildReselectButtonLabel(a, p.accentOnFill, label));
            playBtn.setOnClickListener(view -> promptReselectLineOrEpisode(a));
            return;
        }
        playBtn.setText(buildPlayButtonLabel(a, p.accentOnFill, action.buttonLabel));
        playBtn.setOnClickListener(
                view -> {
                    a.resumeAt = action.resumePositionMs;
                    if (fromCrossSource && action.resumePositionMs >= 5000) {
                        a.toast(
                                "已同步跨源进度 · 从 "
                                        + PlaybackController.formatTime(action.resumePositionMs)
                                        + " 继续");
                    }
                    handleDetailEpisodeTap(
                            a,
                            site,
                            video,
                            action.line,
                            action.episode,
                            action.episodeIndex + 1,
                            true);
                });
    }

    private static void handleDetailEpisodeTap(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            int epNumber,
            boolean forcePlay) {
        int tapMode =
                MobilePlaybackPolicy.detailTapMode(
                        a.mobilePrefs().getInt(Prefs.DETAIL_TAP_MODE, 0),
                        a.inlinePlayer != null && !isInlinePlayerClosed(a.inlinePlayer));
        if (!forcePlay && tapMode == 2) {
            awaitingExplicitReselection = false;
            userSelectedDetailTarget = true;
            selectedEpisodeLine = line.name == null ? "" : line.name;
            selectedEpisodeLineId = line.lineId();
            selectedEpisodeLineIndex =
                    video != null && video.lines != null ? video.lines.indexOf(line) : -1;
            selectedEpisodeIndex = Math.max(0, epNumber - 1);
            if (selectedEpisodeLineIndex >= 0) {
                activeDetailLineIndex = selectedEpisodeLineIndex;
            }
            refreshSelectedEpisodeHighlight(
                    a, selectedEpisodeLineId, selectedEpisodeLine, selectedEpisodeIndex);
            View playBtnView = a.root == null ? null : a.root.findViewWithTag("detail-play");
            if (playBtnView instanceof Button) {
                Button playBtn = (Button) playBtnView;
                MobileTheme.Palette p = MobileTheme.of(a);
                String playLbl = formatPlayEpisodeLabel(ep.name, epNumber);
                final int savedResume = a.resumeAt;
                playBtn.setText(buildPlayButtonLabel(a, p.accentOnFill, playLbl));
                playBtn.setOnClickListener(
                        v -> {
                            a.resumeAt = savedResume;
                            handleDetailEpisodeTap(a, site, video, line, ep, epNumber, true);
                        });
                MobileMotion.popBounce(playBtn);
            }
            a.toast("已选中：" + ep.name + "（点击上方主播放钮开始播放）");
            return;
        }
        if (tapMode == 0 && a.root != null) {
            MobileInlinePlayer inline = obtainInlinePlayer(a);
            if (inline != null) {
                SeasonMeta sm = parseSeasonMeta(video.title);
                boolean directLocalFixture =
                        site != null
                                && "qa_fixture".equals(site.key)
                                && ep != null
                                && ep.url != null
                                && ep.url.startsWith("file://");
                if (directLocalFixture) {
                    inline.startEpisode(
                            site,
                            video,
                            line,
                            ep,
                            activeTmdbId,
                            activeTmdbIsTv,
                            sm.seasonNumber,
                            epNumber,
                            ep,
                            false);
                } else {
                    inline.startEpisode(
                            site,
                            video,
                            line,
                            ep,
                            activeTmdbId,
                            activeTmdbIsTv,
                            sm.seasonNumber,
                            epNumber);
                }
                return;
            }
        }
        a.resolvePlayer(site, video, line, ep);
    }

    /**
     * Zero-rebuild fast return from Fullscreen VOD Player back into the retained {@link
     * DetailPostureHost}: re-attaches the already-built Detail view hierarchy in 0ms instead of
     * re-inflating 500+ views and re-running multi-source route queries from scratch.
     */
    static boolean tryResumeRetainedDetailForInlineReturn(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line activeLine,
            Cms.Episode activeEp) {
        if (a == null || a.isFinishing() || site == null || video == null) return false;
        DetailPostureHost host = sActiveHost.get();
        if (host == null || host.a != a || host.root == null) return false;
        Cms.Site hostSite =
                host.activeSiteRef != null && host.activeSiteRef.length > 0
                        ? host.activeSiteRef[0]
                        : null;
        Cms.Video hostVideo =
                host.activeVideoRef != null && host.activeVideoRef.length > 0
                        ? host.activeVideoRef[0]
                        : null;
        if (hostSite == null
                || hostVideo == null
                || !java.util.Objects.equals(hostSite.key, site.key)
                || !java.util.Objects.equals(hostVideo.id, video.id)) {
            return false;
        }
        if (MobileTheme.isDark(a) != (MobileTheme.of(a).isDark)) {
            return false;
        }
        if (host.root.getParent() instanceof ViewGroup) {
            View content = a.findViewById(android.R.id.content);
            if (host.root.getParent() != content) {
                ((ViewGroup) host.root.getParent()).removeView(host.root);
            }
        }
        host.generation = a.generation;
        a.root = host.root;
        a.setContentView(host.root);
        a.watchRootLayout(host.root);
        a.scroll = host.activeScrollView != null ? host.activeScrollView : host.scrollView;
        markMobileDetailScreen(a);
        if (activeLine != null && activeEp != null) {
            syncActiveEpisodeHighlight(a, activeLine, activeEp);
        }
        host.applyPostureLayout(computeDetailPostureSpec(a));
        ImageLoader.resumeMissingPosters(a, host.root);
        return true;
    }

    static MobileInlinePlayer obtainInlinePlayer(MainActivity a) {
        if (a == null || a.root == null) return null;
        View slotView = a.root.findViewWithTag("detail-inline-slot");
        DetailPostureHost host = sActiveHost.get();
        if (!(slotView instanceof FrameLayout)
                && host != null
                && host.a == a
                && host.generation == a.generation) {
            slotView = host.inlineSlot;
        }
        if (!(slotView instanceof FrameLayout)) return null;
        final FrameLayout slot = (FrameLayout) slotView;
        View nav = a.root.findViewWithTag("detail-top-nav");
        if (nav == null && host != null && host.a == a) nav = host.topNavRow;
        final View finalNav = nav;
        if (finalNav != null) finalNav.setVisibility(View.GONE);
        if (a.inlinePlayer != null && isInlinePlayerClosed(a.inlinePlayer)) {
            a.inlinePlayer = null;
        }
        if (a.inlinePlayer == null) {
            a.inlinePlayer =
                    new MobileInlinePlayer(
                            a,
                            slot,
                            () -> {
                                if (finalNav != null) finalNav.setVisibility(View.VISIBLE);
                                DetailPostureHost liveHost = sActiveHost.get();
                                if (liveHost != null
                                        && liveHost.a == a
                                        && liveHost.generation == a.generation) {
                                    liveHost.syncInlineDisplayState();
                                }
                            });
            if (slot.getVisibility() == View.VISIBLE
                    && host != null
                    && host.a == a
                    && host.generation == a.generation) {
                host.syncInlineDisplayState();
            }
        } else if (host != null && host.a == a && host.activeSpec != null) {
            int safeT = Math.max(getStatusBarHeight(a), host.activeSpec.combinedSafeInsetsPx.top);
            int targetW =
                    host.currentLayoutKind == DETAIL_KIND_TWO_PANE
                            ? Math.max(a.dp(180), host.lastHeroStageWidthPx)
                            : host.activeSpec.windowWidthPx;
            int targetH =
                    host.currentLayoutKind == DETAIL_KIND_TABLETOP
                            ? Math.max(a.dp(180), host.activeSpec.detailTopMediaPaneHeightPx)
                            : Math.max(
                                    a.dp(180),
                                    Math.min(
                                            Math.round(host.activeSpec.windowHeightPx * 0.48f),
                                            Math.round(targetW * 9f / 16f) + safeT));
            rebindLiveInlinePlayer(
                    a,
                    slot,
                    targetW,
                    targetH,
                    host.currentLayoutKind == DETAIL_KIND_TABLETOP ? 0 : safeT);
        }
        return a.inlinePlayer;
    }

    static void bindTouchFeedback(View v) {
        MobileMotion.bindPress(v, 0.95f);
    }

    static GradientDrawable glassBg(
            MainActivity a, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(a.dp(radiusDp));
        gd.setStroke(Math.max(1, a.dp(0.8f)), strokeColor);
        return gd;
    }

    static int getStatusBarHeight(MainActivity a) {
        return a.statusBarHeight();
    }

    static int defaultAmbientForTitle(String title) {
        int[] palette = {
            0xFF1A2A22, // Deep pine
            0xFF182436, // Deep midnight blue
            0xFF281C32, // Deep plum
            0xFF2C2018, // Deep warm umber
            0xFF162C2E, // Deep teal
            0xFF291C24 // Deep burgundy
        };
        int h = title == null ? 0 : Math.abs(title.hashCode());
        return palette[h % palette.length];
    }

    static int extractAmbientColor(Bitmap bmp, int fallback) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 4 || bmp.getHeight() < 4) {
            return fallback;
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        long rSum = 0, gSum = 0, bSum = 0, weightSum = 0;
        int startY = (int) (h * 0.35f);
        int stepX = Math.max(1, w / 24);
        int stepY = Math.max(1, (h - startY) / 24);
        float[] hsv = new float[3];
        for (int y = startY; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int c = bmp.getPixel(x, y);
                int alpha = Color.alpha(c);
                if (alpha < 128) continue;
                Color.colorToHSV(c, hsv);
                long weight = 1 + (long) (hsv[1] * 8f);
                if (hsv[2] > 0.12f && hsv[2] < 0.92f) weight += 3;
                rSum += Color.red(c) * weight;
                gSum += Color.green(c) * weight;
                bSum += Color.blue(c) * weight;
                weightSum += weight;
            }
        }
        if (weightSum <= 0) return fallback;
        int r = (int) (rSum / weightSum);
        int g = (int) (gSum / weightSum);
        int b = (int) (bSum / weightSum);
        Color.RGBToHSV(r, g, b, hsv);
        if (hsv[1] < 0.22f && hsv[1] > 0.04f) {
            hsv[1] = 0.28f;
        } else {
            hsv[1] = Math.min(0.65f, hsv[1] * 1.15f);
        }
        hsv[2] = Math.max(0.16f, Math.min(0.26f, hsv[2] * 0.40f));
        return Color.HSVToColor(hsv);
    }

    static final class EpisodeDisplay {
        final String cleanTitle;
        final String specBadge;

        EpisodeDisplay(String cleanTitle, String specBadge) {
            this.cleanTitle = cleanTitle;
            this.specBadge = specBadge;
        }
    }

    /**
     * Pure-JVM lock-state gate for episode-name cleaning: when AI Lab is locked, masks a stored
     * mode {@code 2} (AI deep clean) down to {@code 0} (local regex clean) WITHOUT erasing the
     * persisted preference, so re-unlocking AI Lab automatically restores the user's prior choice.
     */
    static int effectiveEpisodeCleanMode(int storedMode, boolean aiUnlocked) {
        if (storedMode == 2 && !aiUnlocked) return 0;
        return storedMode;
    }

    static String episodeCleanPillLabel(int storedMode, boolean aiUnlocked) {
        int eff = effectiveEpisodeCleanMode(storedMode, aiUnlocked);
        return eff == 2 ? "AI净化" : (eff == 0 ? "净化" : "原集名");
    }

    static int nextEpisodeCleanMode(int storedMode, boolean aiUnlocked, boolean aiConfigured) {
        int eff = effectiveEpisodeCleanMode(storedMode, aiUnlocked);
        if (!aiUnlocked || !aiConfigured) {
            return eff == 0 ? 1 : 0;
        }
        return eff == 0 ? 2 : (eff == 2 ? 1 : 0);
    }

    static EpisodeDisplay parseEpisodeDisplay(String rawName, int epNumber) {
        MainActivity act = MainActivity.activeActivity;
        boolean aiUnlocked = act != null && !act.isTvDevice() && AiBetaGate.isUnlocked(act);
        int storedMode =
                act != null && !act.isTvDevice()
                        ? act.mobilePrefs().getInt(Prefs.EPISODE_CLEAN_MODE, 0)
                        : 0;
        return parseEpisodeDisplay(rawName, epNumber, aiUnlocked, storedMode);
    }

    static EpisodeDisplay parseEpisodeDisplay(
            String rawName, int epNumber, boolean aiUnlocked, int storedMode) {
        int cleanMode = effectiveEpisodeCleanMode(storedMode, aiUnlocked);
        if (cleanMode == 1) {
            String raw =
                    rawName == null || rawName.trim().isEmpty() ? ("E" + epNumber) : rawName.trim();
            return new EpisodeDisplay(raw, null);
        }
        if (cleanMode == 2 && rawName != null && activeAiEpisodeTitles.containsKey(rawName)) {
            EpisodeNameCleaner.CleanedEpisode base =
                    EpisodeNameCleaner.clean(rawName, "", epNumber);
            return new EpisodeDisplay(activeAiEpisodeTitles.get(rawName), base.specBadge);
        }
        EpisodeNameCleaner.CleanedEpisode c = EpisodeNameCleaner.clean(rawName, "", epNumber);
        String label =
                (c.subtitle != null && !c.subtitle.isEmpty() && !c.shortLabel.contains(c.subtitle))
                        ? (c.shortLabel + " " + c.subtitle)
                        : c.shortLabel;
        return new EpisodeDisplay(label, c.specBadge);
    }

    /** API-23-safe gate predicate evaluated once per episode-list render pass. */
    interface GateCheck {
        boolean isUnlocked();
    }

    /**
     * Pure-JVM episode display batch renderer: evaluates {@code gateCheck} strictly ONCE per render
     * pass regardless of whether the episode list has 50 or 200 items, avoiding O(N) Ed25519
     * signature verification on the UI thread.
     */
    static List<EpisodeDisplay> formatEpisodeDisplaysForRender(
            List<Cms.Episode> episodes, int storedMode, GateCheck gateCheck) {
        List<EpisodeDisplay> out = new ArrayList<>();
        if (episodes == null || episodes.isEmpty()) return out;
        boolean aiUnlocked = gateCheck != null && gateCheck.isUnlocked();
        for (int i = 0; i < episodes.size(); i++) {
            Cms.Episode ep = episodes.get(i);
            String name = ep == null ? "" : ep.name;
            out.add(parseEpisodeDisplay(name, i + 1, aiUnlocked, storedMode));
        }
        return out;
    }

    static String formatPlayEpisodeLabel(String rawName, int epNumber) {
        return formatPlayEpisodeLabel(parseEpisodeDisplay(rawName, epNumber), epNumber);
    }

    static String formatPlayEpisodeLabel(
            String rawName, int epNumber, boolean aiUnlocked, int storedMode) {
        return formatPlayEpisodeLabel(
                parseEpisodeDisplay(rawName, epNumber, aiUnlocked, storedMode), epNumber);
    }

    private static final Pattern PLAY_LABEL_CN_EP_PATTERN =
            Pattern.compile("第\\s*([一二三四五六七八九十百零两\\d]+)\\s*([集话期篇])");
    private static final Pattern PLAY_LABEL_ENUM_PATTERN = Pattern.compile("(?i)^[Ee]\\d+$");
    private static final Pattern PLAY_LABEL_CODEC_PATTERN =
            Pattern.compile(
                    "(?i).*(1080|2160|720|4k|web|h264|h265|x264|x265|ddp|aac|hdr|dv|remux|bluray).*");

    private static String formatPlayEpisodeLabel(EpisodeDisplay disp, int epNumber) {
        String clean = disp.cleanTitle == null ? "" : disp.cleanTitle.trim();
        Matcher mEp = PLAY_LABEL_CN_EP_PATTERN.matcher(clean);
        if (mEp.find()) {
            return "第 " + mEp.group(1) + " " + mEp.group(2);
        }
        if (PLAY_LABEL_ENUM_PATTERN.matcher(clean).matches()) {
            return "第 " + epNumber + " 集";
        }
        if (clean.length() > 10
                || clean.contains(".")
                || PLAY_LABEL_CODEC_PATTERN.matcher(clean).matches()) {
            return "第 " + epNumber + " 集";
        }
        return clean.isEmpty() ? ("第 " + epNumber + " 集") : clean;
    }

    /**
     * Full-screen portrait backdrop canvas that renders:
     * 1. Day/Night semantic {@code bgCanvas} below the poster hero
     * 2. Full-bleed poster from physical y=0 with cinematic dark top & bottom readability scrims
     *    so white overlay titles and floating nav buttons remain sharp over any poster artwork
     * 3. Smooth scroll-driven blur & dark veil cross-fade when scrolling into the episode list.
     */
    static final class PortraitBackdropView extends View {
        private final MainActivity a;
        private final int posterWindowHeight;
        private final int topScrimHeight;
        private int ambientColor;
        private Bitmap rawBitmap;
        private Bitmap blurredBitmap;
        private boolean inlinePoster;
        private float scrollProgress = 0f;
        private int blurStartY;
        private int revision = 0;

        private final Paint bitmapPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix drawMatrix = new Matrix();

        PortraitBackdropView(
                MainActivity activity,
                int posterWindowHeight,
                int topScrimHeight,
                int initAmbient) {
            super(activity);
            this.a = activity;
            this.posterWindowHeight = posterWindowHeight;
            this.topScrimHeight = topScrimHeight;
            this.ambientColor = initAmbient;
            this.blurStartY = Math.round(posterWindowHeight * 0.56f);
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        void setInlinePoster(boolean inline) {
            inlinePoster = inline;
            invalidate();
        }

        void setBlurStartY(int y) {
            int clamped = Math.max(a.dp(120), Math.min(posterWindowHeight - a.dp(40), y));
            if (Math.abs(clamped - blurStartY) > a.dp(2)) {
                blurStartY = clamped;
                invalidate();
            }
        }

        void setScrollOffset(int scrollY) {
            float maxScroll = Math.max(1f, a.dp(320));
            float next = Math.max(0f, Math.min(1f, scrollY / maxScroll));
            if (Math.abs(next - scrollProgress) > 0.008f) {
                scrollProgress = next;
                invalidate();
            }
        }

        void setPosterBitmap(Bitmap bmp, Runnable onAmbientChanged) {
            this.rawBitmap = bmp;
            final int token = ++revision;
            final int gen = a.generation;
            if (bmp == null) {
                blurredBitmap = null;
                invalidate();
                return;
            }
            a.artwork.execute(
                    () -> {
                        int extracted = extractAmbientColor(bmp, ambientColor);
                        final int bw = 84, bh = 126, r = 4;
                        Bitmap small = Bitmap.createScaledBitmap(bmp, bw, bh, true);
                        int[] pixels = new int[bw * bh];
                        small.getPixels(pixels, 0, bw, 0, 0, bw, bh);
                        if (small != bmp) small.recycle();
                        int[] tmp = new int[bw * bh];
                        // 3-pass separable box blur: O(w*h*(2r+1)) instead of O(w*h*(2r+1)^2) (~8x
                        // faster)
                        for (int pass = 0; pass < 3; pass++) {
                            for (int y = 0; y < bh; y++) {
                                int row = y * bw;
                                for (int x = 0; x < bw; x++) {
                                    int sr = 0, sg = 0, sb = 0;
                                    for (int dx = -r; dx <= r; dx++) {
                                        int nx = x + dx;
                                        if (nx < 0) nx = 0;
                                        else if (nx >= bw) nx = bw - 1;
                                        int c = pixels[row + nx];
                                        sr += (c >> 16) & 0xFF;
                                        sg += (c >> 8) & 0xFF;
                                        sb += c & 0xFF;
                                    }
                                    tmp[row + x] =
                                            0xFF000000
                                                    | ((sr / 9) << 16)
                                                    | ((sg / 9) << 8)
                                                    | (sb / 9);
                                }
                            }
                            for (int x = 0; x < bw; x++) {
                                for (int y = 0; y < bh; y++) {
                                    int sr = 0, sg = 0, sb = 0;
                                    for (int dy = -r; dy <= r; dy++) {
                                        int ny = y + dy;
                                        if (ny < 0) ny = 0;
                                        else if (ny >= bh) ny = bh - 1;
                                        int c = tmp[ny * bw + x];
                                        sr += (c >> 16) & 0xFF;
                                        sg += (c >> 8) & 0xFF;
                                        sb += c & 0xFF;
                                    }
                                    pixels[y * bw + x] =
                                            0xFF000000
                                                    | ((sr / 9) << 16)
                                                    | ((sg / 9) << 8)
                                                    | (sb / 9);
                                }
                            }
                        }
                        final Bitmap soft =
                                Bitmap.createBitmap(pixels, bw, bh, Bitmap.Config.ARGB_8888);
                        a.ui.post(
                                () -> {
                                    if (token != revision
                                            || gen != a.generation
                                            || a.isFinishing()) {
                                        soft.recycle();
                                        return;
                                    }
                                    Bitmap prev = blurredBitmap;
                                    ambientColor = extracted;
                                    blurredBitmap = soft;
                                    if (prev != null && prev != soft && !prev.isRecycled()) {
                                        prev.recycle();
                                    }
                                    if (onAmbientChanged != null) onAmbientChanged.run();
                                    invalidate();
                                });
                    });
            invalidate();
        }

        int getAmbientColor() {
            return ambientColor;
        }

        Bitmap getPosterBitmap() {
            return rawBitmap;
        }

        private void configureCenterCropMatrix(Bitmap bmp, int targetW, int targetH) {
            drawMatrix.reset();
            float bw = bmp.getWidth();
            float bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0 || targetW <= 0 || targetH <= 0) return;
            float scale = Math.max(targetW / bw, targetH / bh);
            float dx = (targetW - bw * scale) * 0.5f;
            float dy = (targetH - bh * scale) * 0.24f;
            drawMatrix.setScale(scale, scale);
            drawMatrix.postTranslate(dx, dy);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (inlinePoster) {
                canvas.drawColor(ambientColor);
                if (rawBitmap != null && !rawBitmap.isRecycled()) {
                    configureCenterCropMatrix(rawBitmap, w, h);
                    bitmapPaint.setAlpha(255);
                    canvas.drawBitmap(rawBitmap, drawMatrix, bitmapPaint);
                }
                return;
            }

            MobileTheme.Palette p = MobileTheme.of(a);
            int scrimBase = p.isDark ? ambientColor : 0xFF0A0B0E;

            canvas.drawColor(p.bgCanvas);

            int winH = Math.min(h, posterWindowHeight);
            int bTop = Math.max(a.dp(120), Math.min(winH - a.dp(56), blurStartY - a.dp(12)));
            int bFull = Math.min(winH, bTop + a.dp(54));

            if (winH > 0) {
                gradientPaint.setShader(null);
                gradientPaint.setColor(scrimBase);
                canvas.drawRect(0, 0, w, winH, gradientPaint);
            }

            if (rawBitmap != null && !rawBitmap.isRecycled() && winH > 0) {
                int save = canvas.saveLayer(0, 0, w, winH, null);
                configureCenterCropMatrix(rawBitmap, w, winH);
                bitmapPaint.setAlpha(255);
                canvas.drawBitmap(rawBitmap, drawMatrix, bitmapPaint);

                if (blurredBitmap != null && !blurredBitmap.isRecycled()) {
                    int blurLayer = canvas.saveLayer(0, 0, w, winH, null);
                    configureCenterCropMatrix(blurredBitmap, w, winH);
                    bitmapPaint.setAlpha(255);
                    canvas.drawBitmap(blurredBitmap, drawMatrix, bitmapPaint);

                    int topBlurAlpha = Math.round(scrollProgress * 220f);
                    int topMaskColor =
                            (Math.max(0, Math.min(255, topBlurAlpha)) << 24) | 0x00FFFFFF;
                    float stopTop = Math.max(0.05f, Math.min(0.88f, bTop / (float) winH));
                    float stopFull =
                            Math.max(stopTop + 0.04f, Math.min(0.96f, bFull / (float) winH));
                    maskPaint.setShader(
                            new LinearGradient(
                                    0,
                                    0,
                                    0,
                                    winH,
                                    new int[] {topMaskColor, topMaskColor, 0xFFFFFFFF, 0xFFFFFFFF},
                                    new float[] {0f, stopTop, stopFull, 1f},
                                    Shader.TileMode.CLAMP));
                    canvas.drawRect(0, 0, w, winH, maskPaint);
                    maskPaint.setShader(null);
                    canvas.restoreToCount(blurLayer);
                }
                canvas.restoreToCount(save);
            }

            if (topScrimHeight > 0) {
                gradientPaint.setShader(
                        new LinearGradient(
                                0,
                                0,
                                0,
                                topScrimHeight + a.dp(32),
                                new int[] {
                                    withAlpha(0x0A0B0E, 140),
                                    withAlpha(0x0A0B0E, 52),
                                    Color.TRANSPARENT
                                },
                                new float[] {0f, 0.55f, 1f},
                                Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, topScrimHeight + a.dp(32), gradientPaint);
                gradientPaint.setShader(null);
            }

            int lockTop = Math.max(0, bTop - a.dp(42));
            gradientPaint.setShader(
                    new LinearGradient(
                            0,
                            lockTop,
                            0,
                            winH,
                            new int[] {
                                Color.TRANSPARENT,
                                withAlpha(scrimBase, 150),
                                withAlpha(scrimBase, 224),
                                withAlpha(scrimBase, 245)
                            },
                            new float[] {0f, 0.34f, 0.72f, 1f},
                            Shader.TileMode.CLAMP));
            canvas.drawRect(0, lockTop, w, winH, gradientPaint);
            gradientPaint.setShader(null);

            if (scrollProgress > 0.01f && winH > 0) {
                int veilAlpha = Math.round(scrollProgress * 110f);
                gradientPaint.setColor(withAlpha(scrimBase, veilAlpha));
                canvas.drawRect(0, 0, w, winH, gradientPaint);
            }
        }

        private static int withAlpha(int rgb, int alpha) {
            return (Math.max(0, Math.min(255, alpha)) << 24) | (rgb & 0x00FFFFFF);
        }
    }

    /**
     * Hidden ImageView hook passed to {@code a.poster(url, proxyImage, true)} so whenever
     * MainActivity's artwork loader finishes decoding the poster Bitmap, it feeds
     * {@link PortraitBackdropView}.
     */
    /**
     * Resolution-monotone gate for detail posters: prevents a slower low-resolution CMS thumbnail
     * from overwriting an already-applied HD portrait poster.
     */
    static boolean shouldAcceptPosterBitmap(
            int curW, int curH, int newW, int newH, boolean newIsHd) {
        if (newW <= 0 || newH <= 0) return false;
        if (curW <= 0 || curH <= 0) return true;
        long curArea = (long) curW * (long) curH;
        long newArea = (long) newW * (long) newH;
        if (newArea < curArea) return false;
        return newArea > Math.round(curArea * 1.05) || (newIsHd && newArea >= curArea);
    }

    /** UI thread only. A preview must not supersede its own pending landscape request. */
    static final class ArtworkBinding {
        private long generation;
        private boolean landscapeApplied;
        private boolean wide;

        void begin(long generation, boolean preferLandscape) {
            this.generation = generation;
            wide = preferLandscape;
            if (!wide) landscapeApplied = false;
        }

        boolean accept(long candidate, boolean landscape) {
            if (candidate != generation || (landscapeApplied && !landscape)) return false;
            landscapeApplied = wide && landscape;
            return true;
        }

        long previewGeneration() {
            return landscapeApplied ? -1 : generation;
        }
    }

    static final class PosterHookImageView extends ImageView {
        private final PortraitBackdropView target;
        private final Runnable onLoaded;
        final int targetW;
        final int targetH;
        private int bestW;
        private int bestH;

        PosterHookImageView(MainActivity a, PortraitBackdropView target, Runnable onLoaded) {
            super(a);
            this.target = target;
            this.onLoaded = onLoaded;
            setScaleType(ScaleType.CENTER_CROP);
            this.targetW = Math.max(1080, a.windowWidth());
            this.targetH = Math.max(1620, Math.round(targetW * 1.5f));
            setLayoutParams(new FrameLayout.LayoutParams(targetW, targetH));
            layout(0, 0, targetW, targetH);
        }

        void applyPosterBitmap(Bitmap bm, boolean isHd) {
            if (bm == null || bm.isRecycled()) return;
            int w = bm.getWidth();
            int h = bm.getHeight();
            if (!shouldAcceptPosterBitmap(bestW, bestH, w, h, isHd)) {
                return;
            }
            bestW = w;
            bestH = h;
            super.setImageBitmap(bm);
            target.setPosterBitmap(bm, onLoaded);
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            applyPosterBitmap(bm, false);
        }
    }

    static void refreshEpisodeStillBitmaps(View v, Bitmap hdBmp) {
        if (v == null || hdBmp == null || hdBmp.isRecycled()) return;
        if (v instanceof EpisodeStillCropView) {
            EpisodeStillCropView cropView = (EpisodeStillCropView) v;
            if (!cropView.hasCustomStill()) {
                cropView.setImageBitmap(hdBmp);
            }
            return;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                refreshEpisodeStillBitmaps(vg.getChildAt(i), hdBmp);
            }
        }
    }

    private static final Pattern STILL_EP_CN_PATTERN =
            Pattern.compile(
                    "(?i)^(?:第\\s*[一二三四五六七八九十百零两0-9]+\\s*季\\s*)?第\\s*([一二三四五六七八九十百零两0-9]{1,5})\\s*[集话期](?:$|\\W).*");
    private static final Pattern STILL_EP_LATIN_PATTERN =
            Pattern.compile("(?i)^(?:S\\d{1,2}\\s*[._ -]?)?EP?\\s*0*([1-9]\\d{0,3})(?:$|\\W).*");
    private static final Pattern STILL_EP_BARE_PATTERN = Pattern.compile("^0*([1-9]\\d{0,2})$");
    private static final Pattern STILL_EP_EMBED_SEASON_EP =
            Pattern.compile(
                    "(?i)(?:^|[^a-z0-9])S\\d{1,2}\\s*[._ -]?E0*([1-9]\\d{0,3})(?:$|[^0-9])");
    private static final Pattern STILL_EP_EMBED_EP =
            Pattern.compile("(?i)(?:^|[^a-z0-9])EP?\\s*0*([1-9]\\d{0,3})(?:$|[^0-9a-z])");
    private static final Pattern STILL_EP_EMBED_CN =
            Pattern.compile("第\\s*([一二三四五六七八九十百零两0-9]{1,5})\\s*[集话期]");
    private static final Pattern STILL_EP_MEDIA_EXT =
            Pattern.compile("(?i)\\.(?:mp4|mkv|ts|m2ts|avi|mov|flv|wmv|webm|rmvb|mpg|mpeg)$");
    private static final Pattern STILL_EP_SKIP_PATTERN =
            Pattern.compile("(?i).*(预告|花絮|彩蛋|特辑|番外|先导|特别篇|SP\\d*|OVA|PV).*");
    private static final Pattern GENERIC_EP_NAME_PATTERN =
            Pattern.compile(
                    "(?i)^(?:第\\s*[一二两三四五六七八九十百零〇0-9]+\\s*[集话期]|Episode\\s*\\d+|EP?\\s*0*\\d+|\\d+)$");

    /**
     * Pure-JVM episode number resolution for matching per-episode TMDB stills, titles, and
     * overviews even when a line is sorted newest-first, offset, or uses netdisk prefixes such as
     * {@code 【韩剧】 01} / {@code [1.74GB] F- 01.mp4} / {@code [LIBVIO]求婚大作战日版02}. Returns
     * {@code -1} for previews/extras.
     */
    static int resolveEpisodeNumberForStill(Cms.Episode ep, int posIdx, int offset) {
        return resolveEpisodeNumberForStill(ep, posIdx, offset, "");
    }

    static int resolveEpisodeNumberForStill(
            Cms.Episode ep, int posIdx, int offset, String workTitle) {
        String label = ep != null && ep.name != null ? ep.name.trim() : "";
        if (!label.isEmpty()) {
            if (STILL_EP_SKIP_PATTERN.matcher(label).matches()) return -1;
            Matcher m1 = STILL_EP_CN_PATTERN.matcher(label);
            if (m1.matches()) {
                int n = EpisodeNameCleaner.parseChineseInt(m1.group(1), 0);
                if (n > 0) return Math.max(1, n + offset);
            }
            Matcher m2 = STILL_EP_LATIN_PATTERN.matcher(label);
            if (m2.matches()) {
                int n = EpisodeNameCleaner.parseChineseInt(m2.group(1), 0);
                if (n > 0) return Math.max(1, n + offset);
            }
            Matcher m3 = STILL_EP_BARE_PATTERN.matcher(label);
            if (m3.matches()) {
                int n = EpisodeNameCleaner.parseChineseInt(m3.group(1), 0);
                if (n > 0) return Math.max(1, n + offset);
            }
            Matcher m4 = STILL_EP_EMBED_SEASON_EP.matcher(label);
            if (m4.find()) {
                int n = EpisodeNameCleaner.parseChineseInt(m4.group(1), 0);
                if (n > 0) return Math.max(1, n + offset);
            }
            Matcher m5 = STILL_EP_EMBED_CN.matcher(label);
            if (m5.find()) {
                int n = EpisodeNameCleaner.parseChineseInt(m5.group(1), 0);
                if (n > 0) return Math.max(1, n + offset);
            }
            Matcher m6 = STILL_EP_EMBED_EP.matcher(label);
            if (m6.find()) {
                int n = EpisodeNameCleaner.parseChineseInt(m6.group(1), 0);
                if (n > 0) return Math.max(1, n + offset);
            }
            String stripped = STILL_EP_MEDIA_EXT.matcher(label).replaceFirst("").trim();
            int trailingEp = EpisodeNameCleaner.extractTrailingEpisodeNumber(stripped, workTitle);
            if (trailingEp > 0) {
                return Math.max(1, trailingEp + offset);
            }
        }
        return Math.max(1, posIdx + 1 + offset);
    }

    static String tmdbVideoKey(Cms.Site site, Cms.Video video) {
        String sKey = site != null && site.key != null ? site.key.trim() : "";
        String vId = video != null && video.id != null ? video.id.trim() : "";
        String vTitle = video != null && video.title != null ? video.title.trim() : "";
        return sKey + "|" + vId + "|" + vTitle;
    }

    static String resolveEpisodeDisplayTitle(
            int episodeNumber,
            String fallbackHeadline,
            boolean multiEpisode,
            Map<Integer, TmdbService.EpisodeStill> episodes,
            org.json.JSONObject boundWork,
            String workTitle,
            String rawEpName) {
        String official = MobileSeriesScrape.episodeTitle(boundWork, workTitle, rawEpName);
        if (!official.isEmpty() && !GENERIC_EP_NAME_PATTERN.matcher(official).matches()) {
            return official;
        }
        if (episodeNumber > 0 && boundWork != null) {
            org.json.JSONObject boundTitles = boundWork.optJSONObject("episodes");
            if (boundTitles != null) {
                String bt =
                        Cms.optSafeString(boundTitles, String.valueOf(episodeNumber), "").trim();
                if (!bt.isEmpty() && !GENERIC_EP_NAME_PATTERN.matcher(bt).matches()) {
                    return bt;
                }
            }
        }
        if (episodeNumber > 0 && episodes != null) {
            TmdbService.EpisodeStill tmdbEp = episodes.get(episodeNumber);
            if (tmdbEp != null && tmdbEp.name != null) {
                String name = tmdbEp.name.trim();
                if (!name.isEmpty() && !GENERIC_EP_NAME_PATTERN.matcher(name).matches()) {
                    return name;
                }
            }
        }
        return fallbackHeadline == null ? "" : fallbackHeadline;
    }

    static String resolveEpisodeDisplayOverview(
            int episodeNumber,
            Map<Integer, TmdbService.EpisodeStill> episodes,
            org.json.JSONObject boundWork,
            String workTitle,
            String rawEpName) {
        String official = MobileSeriesScrape.episodeOverview(boundWork, workTitle, rawEpName);
        if (!official.isEmpty()) {
            return sanitizeSynopsisText(official);
        }
        if (episodeNumber > 0 && boundWork != null) {
            org.json.JSONObject boundOverviews = boundWork.optJSONObject("episodeOverviews");
            if (boundOverviews != null) {
                String bo =
                        Cms.optSafeString(boundOverviews, String.valueOf(episodeNumber), "").trim();
                if (!bo.isEmpty()) {
                    return sanitizeSynopsisText(bo);
                }
            }
        }
        if (episodeNumber > 0 && episodes != null) {
            TmdbService.EpisodeStill tmdbEp = episodes.get(episodeNumber);
            if (tmdbEp != null && tmdbEp.overview != null && !tmdbEp.overview.trim().isEmpty()) {
                return sanitizeSynopsisText(tmdbEp.overview);
            }
        }
        return "";
    }

    static String formatEpisodeCardSubMeta(
            String yearPrefix,
            int displayPos,
            int episodeNumber,
            boolean multiEpisode,
            String specBadge,
            TmdbService.EpisodeStill tmdbEp) {
        StringBuilder sb = new StringBuilder();
        if (!multiEpisode) {
            if (yearPrefix != null && !yearPrefix.isEmpty()) sb.append(yearPrefix);
            sb.append("正片");
        } else {
            int shownNum = episodeNumber > 0 ? episodeNumber : Math.max(1, displayPos);
            boolean hasDetailFact =
                    tmdbEp != null
                            && (tmdbEp.runtimeMinutes > 0
                                    || (tmdbEp.airDate != null
                                            && !tmdbEp.airDate.trim().isEmpty()));
            if (!hasDetailFact && yearPrefix != null && !yearPrefix.isEmpty()) {
                sb.append(yearPrefix);
            }
            sb.append("第").append(shownNum).append("集");
            if (tmdbEp != null && tmdbEp.runtimeMinutes > 0) {
                sb.append(" · ").append(tmdbEp.runtimeMinutes).append("分钟");
            } else if (tmdbEp != null
                    && tmdbEp.airDate != null
                    && !tmdbEp.airDate.trim().isEmpty()) {
                sb.append(" · ").append(tmdbEp.airDate.trim());
            }
        }
        if (specBadge != null && !specBadge.trim().isEmpty()) {
            sb.append(" · ").append(specBadge.trim());
        }
        return sb.toString();
    }

    /**
     * Resolves the best available episode subtitle (manual scrape binding first, then live
     * auto-scraped TMDB season metadata for the active work) for full-screen player header &
     * episode switcher display.
     */
    static String resolveActiveEpisodeTitle(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode episode, int fallbackIdx) {
        if (video == null || episode == null) return "";
        org.json.JSONObject boundWork = a != null ? MobileSeriesScrape.load(a, site, video) : null;
        int offset = boundWork == null ? 0 : boundWork.optInt("offset", 0);
        int epNum =
                resolveEpisodeNumberForStill(
                        episode, Math.max(0, fallbackIdx), offset, video.title);
        Map<Integer, TmdbService.EpisodeStill> eps =
                tmdbVideoKey(site, video).equals(activeTmdbVideoKey) ? activeTmdbEpisodes : null;
        return resolveEpisodeDisplayTitle(
                epNum, "", true, eps, boundWork, video.title, episode.name);
    }

    static String resolveEpisodeStillUrl(
            int episodeNumber,
            Map<Integer, TmdbService.EpisodeStill> episodes,
            org.json.JSONObject boundWork) {
        if (episodeNumber <= 0) return "";
        if (episodes != null) {
            TmdbService.EpisodeStill tmdbEp = episodes.get(episodeNumber);
            if (tmdbEp != null && tmdbEp.stillUrl != null && !tmdbEp.stillUrl.trim().isEmpty()) {
                return tmdbEp.stillUrl.trim();
            }
        }
        if (boundWork != null) {
            org.json.JSONObject stills = boundWork.optJSONObject("episodeStills");
            if (stills != null) {
                String url = stills.optString(String.valueOf(episodeNumber), "").trim();
                if (!url.isEmpty()) return url;
            }
        }
        return "";
    }

    static void refreshEpisodeTmdbStills(
            MainActivity a,
            View v,
            Map<Integer, TmdbService.EpisodeStill> episodes,
            org.json.JSONObject boundWork) {
        refreshEpisodeTmdbStills(a, v, "", episodes, boundWork);
    }

    static void refreshEpisodeTmdbStills(
            MainActivity a,
            View v,
            String workTitle,
            Map<Integer, TmdbService.EpisodeStill> episodes,
            org.json.JSONObject boundWork) {
        if (a == null || v == null) return;
        refreshEpisodeStillViews(a, v, episodes, boundWork);
        View bodyHost = v.findViewWithTag("detail-episodes-body");
        if (bodyHost != null) {
            EpisodeSelectionState state = SELECTION_STATES.get(bodyHost);
            if (state != null) {
                for (EpisodeCardHolder holder : state.cards.values()) {
                    if (holder != null) {
                        holder.bindMetadata(a, workTitle, episodes, boundWork);
                    }
                }
            }
        }
    }

    private static void refreshEpisodeStillViews(
            MainActivity a,
            View v,
            Map<Integer, TmdbService.EpisodeStill> episodes,
            org.json.JSONObject boundWork) {
        if (a == null || v == null) return;
        if (v instanceof EpisodeStillCropView) {
            EpisodeStillCropView cropView = (EpisodeStillCropView) v;
            String url = resolveEpisodeStillUrl(cropView.getEpisodeNumber(), episodes, boundWork);
            if (!url.isEmpty()) {
                cropView.setCustomStillBound(true);
                a.poster(url, cropView, false);
            } else if (cropView.hasCustomStill()) {
                cropView.setTag(null);
                cropView.setCustomStillBound(false);
                View bdView = a.root != null ? a.root.findViewWithTag("detail-backdrop") : null;
                Bitmap posterBmp = MainActivity.extractDetailPosterBitmap(bdView);
                if (posterBmp != null && !posterBmp.isRecycled()) {
                    cropView.setImageBitmap(posterBmp);
                }
            }
            return;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                refreshEpisodeStillViews(a, vg.getChildAt(i), episodes, boundWork);
            }
        }
    }

    /**
     * 16:9 Episode Still ImageView that crops a subtle per-episode camera pan from the series
     * poster as fallback and switches to crisp centered 16:9 framing once a real TMDB episode still
     * is bound.
     */
    static final class EpisodeStillCropView extends ImageView {
        private final int epIndex;
        private final int episodeNumber;
        private final Matrix cropMatrix = new Matrix();
        private boolean customStillBound;

        EpisodeStillCropView(MainActivity a, int epIndex) {
            this(a, epIndex, epIndex + 1);
        }

        EpisodeStillCropView(MainActivity a, int epIndex, int episodeNumber) {
            super(a);
            this.epIndex = epIndex;
            this.episodeNumber = episodeNumber;
            setScaleType(ScaleType.MATRIX);
        }

        int getEpisodeNumber() {
            return episodeNumber;
        }

        void setCustomStillBound(boolean bound) {
            this.customStillBound = bound;
            updateCropMatrix(getWidth(), getHeight());
        }

        boolean hasCustomStill() {
            return customStillBound;
        }

        @Override
        protected boolean setFrame(int l, int t, int r, int b) {
            boolean changed = super.setFrame(l, t, r, b);
            updateCropMatrix(r - l, b - t);
            return changed;
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            super.setImageBitmap(bm);
            updateCropMatrix(getWidth(), getHeight());
        }

        private void updateCropMatrix(int vw, int vh) {
            if (getDrawable() == null || vw <= 0 || vh <= 0) return;
            int dw = getDrawable().getIntrinsicWidth();
            int dh = getDrawable().getIntrinsicHeight();
            if (dw <= 0 || dh <= 0) return;
            cropMatrix.reset();
            float baseScale = Math.max((float) vw / dw, (float) vh / dh);
            float scale =
                    customStillBound ? baseScale : baseScale * (1.04f + (epIndex % 4) * 0.03f);
            float ax;
            float ay;
            if (customStillBound) {
                ax = 0.50f;
                ay = 0.50f;
            } else {
                float[] yAnchors = {0.22f, 0.36f, 0.50f, 0.30f, 0.44f};
                float[] xAnchors = {0.50f, 0.38f, 0.62f, 0.45f, 0.55f};
                ax = xAnchors[Math.abs(epIndex) % xAnchors.length];
                ay = yAnchors[Math.abs(epIndex) % yAnchors.length];
            }
            float dx = (vw - dw * scale) * ax;
            float dy = (vh - dh * scale) * ay;
            cropMatrix.setScale(scale, scale);
            cropMatrix.postTranslate(dx, dy);
            setImageMatrix(cropMatrix);
        }
    }

    static void show(MainActivity a, Cms.Site s, Cms.Video listing, Cms.Video ready) {
        if (a.redirectListing(s, listing)) return;

        a.clearPlaybackLoading();
        a.cancelArtwork();
        a.cancelPageRequests();
        if (a.current != null) a.current.home = false;
        activeDetailSiteKey = (s != null && s.key != null) ? s.key : "";
        markMobileDetailScreen(a);
        if (s == null
                || (!SourceController.isConfigOrNetdiskSite(s)
                        && !ConfigCenterBridge.isConfigCenterSite(s))) {
            PluginDialogStyler.clearInteractivePluginUiLeaseIfNoVisibleDialog(a);
        }
        a.stopWeb();
        a.stopMagnet();
        a.releasePlayer();
        a.generation++;

        // Edge-to-edge transparent status bar with crisp white icons over the dark poster hero
        a.applyMobileSystemBars(false, true);
        SourceController.prewarmEngineAsync(a, s);

        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobilePostureLayout.Spec initSpec = computeDetailPostureSpec(a);
        final int topPad = getStatusBarHeight(a);
        final int screenH =
                a.windowHeight() > 0
                        ? a.windowHeight()
                        : a.getResources().getDisplayMetrics().heightPixels;
        final int foregroundHeroH =
                initSpec != null && initSpec.detailHeroHeightPx > 0
                        ? initSpec.detailHeroHeightPx
                        : Math.max(a.dp(360), Math.min(a.dp(500), Math.round(screenH * 0.56f)));
        final int posterWindowH = foregroundHeroH + a.dp(44);
        final int initAmbient = defaultAmbientForTitle(listing.title);
        final int minTouchPx =
                Math.max(a.dp(48), initSpec != null ? initSpec.minTouchTargetPx : a.dp(48));

        activeTmdbId = 0;
        activeTmdbIsTv = true;
        activeTmdbVideoKey = "";
        activeTmdbOriginalTitle = "";
        activeTmdbOriginalLang = "";
        activeTmdbOriginCountries = "";
        activeTmdbBackdropUrl = "";
        activeTmdbGenres = "";
        activeTmdbYear = "";
        activeTmdbOverview = "";
        activeTmdbCast = "";
        activeDoubanYear = "";
        activeDoubanCountries = "";
        activeDoubanGenres = "";
        activeDoubanCategory = "";
        activeDoubanId = WatchHistory.sanitizeDoubanId(listing.doubanId);
        activeDoubanVideoKey = activeDoubanId.isEmpty() ? "" : tmdbVideoKey(s, listing);
        if (activeRouteSession != null) {
            activeRouteSession.cancelAll();
            activeRouteSession = null;
        }
        activeTmdbEpisodes.clear();
        activeAiEpisodeTitles.clear();
        resetDetailSelectionState();
        activeVideoDescending = defaultEpisodeDescending();
        if (a.inlinePlayer != null) {
            a.inlinePlayer.detach();
            a.inlinePlayer = null;
        }

        a.root = new FrameLayout(a);
        a.root.setBackgroundColor(p.bgCanvas);
        a.watchRootLayout(a.root);
        if (!a.suppressTransitionContentView) {
            a.setContentView(a.root);
        }

        final MainActivity.Screen screen = a.current;
        final int ticket = a.generation;
        final Cms.Site[] activeSiteRef = {s};
        final Cms.Video[] activeVideoRef = {listing};
        final DetailPostureHost[] hostRef = {null};
        final boolean[] loadingDetached = {false};
        final ArtworkBinding artworkBinding = new ArtworkBinding();

        LinearLayout outerStack = a.vertical();
        InlineSlot inlineSlot = new InlineSlot(a);
        inlineSlot.setTag("detail-inline-slot");
        inlineSlot.setVisibility(View.GONE);

        FrameLayout stageFrame = new FrameLayout(a);

        // 1. Full-Screen Immersive Backdrop & Poster Layer
        final PortraitBackdropView backdropView =
                new PortraitBackdropView(a, posterWindowH, topPad + a.dp(54), initAmbient);
        backdropView.setTag("detail-backdrop");

        final MobileImmersiveBackdropView immersiveBackdrop = tryCreateImmersiveBackdrop(a);
        if (immersiveBackdrop != null) {
            immersiveBackdrop.setTag("detail-immersive-backdrop");
            immersiveBackdrop.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, or, ob) -> {
                        if (hostRef[0] != null) hostRef[0].syncAmbientRightClearance();
                    });
        }

        final Runnable[] feedPortraitToImmersive = {null};
        final PosterHookImageView posterHook =
                new PosterHookImageView(
                        a,
                        backdropView,
                        () -> {
                            if (feedPortraitToImmersive[0] != null) {
                                feedPortraitToImmersive[0].run();
                            }
                        });
        posterHook.setTag("detail-cover");
        posterHook.setVisibility(View.GONE);
        final String[] resolvedPosterKey = {""};
        final String[] resolvedRatingKey = {""};

        // 2. Main Scrollable Foreground Content + Secondary Scroll for Two-Pane / Tabletop
        final ScrollView scrollView = new ScrollView(a);
        scrollView.setTag("detail-scroll");
        scrollView.setFillViewport(true);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView
                .getViewTreeObserver()
                .addOnScrollChangedListener(
                        () -> backdropView.setScrollOffset(scrollView.getScrollY()));
        a.scroll = scrollView;

        final ScrollView secondaryScrollView = new ScrollView(a);
        secondaryScrollView.setTag("detail-secondary-scroll");
        secondaryScrollView.setFillViewport(true);
        secondaryScrollView.setVerticalScrollBarEnabled(false);

        LinearLayout mainCol = a.vertical();

        // 2A. Foreground Hero Container (white typography over persistent dark poster scrim)
        FrameLayout heroStage = new FrameLayout(a);
        heroStage.setTag("detail-hero");

        LinearLayout heroCenterCol = a.vertical();
        heroCenterCol.setGravity(Gravity.CENTER_HORIZONTAL);
        heroCenterCol.setPadding(a.dp(20), 0, a.dp(20), a.dp(24));

        final MobileArtisticTitleView artisticTitleView = tryCreateArtisticTitleView(a);
        final String initialDisplayTitle =
                resolveDetailDisplayTitle(
                        listing.title,
                        ready != null ? ready.title : null,
                        MobileCuratedDiscovery.isCuratedSite(s));
        final TextView titleView = a.text(initialDisplayTitle, 26, Color.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setGravity(Gravity.CENTER);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setShadowLayer(a.dp(12), 0, a.dp(3), 0xB3000000);
        if (artisticTitleView != null) {
            artisticTitleView.setTag("detail-title");
            heroCenterCol.addView(artisticTitleView, new LinearLayout.LayoutParams(-2, -2));
            titleView.setVisibility(View.GONE);
        } else {
            titleView.setTag("detail-title");
            heroCenterCol.addView(titleView, new LinearLayout.LayoutParams(-1, -2));
        }

        final LinearLayout pillsRow = a.vertical();
        pillsRow.setTag("detail-meta-pills");
        pillsRow.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams pillsRowLp = new LinearLayout.LayoutParams(-1, -2);
        pillsRowLp.topMargin = a.dp(10);
        heroCenterCol.addView(pillsRow, pillsRowLp);
        final int[] currentHeroEpCount = {0};
        final Runnable refreshHeroMeta =
                () -> {
                    if (a.isFinishing() || ticket != a.generation || a.current != screen) return;
                    populateHeroPills(a, pillsRow, activeVideoRef[0], currentHeroEpCount[0]);
                };

        heroCenterCol.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    int titleTopY = heroStage.getTop() + t;
                    backdropView.setBlurStartY(titleTopY);
                });

        // 2B. Day/Night Adaptive Lower Sheet Surface (`bgCanvas`, rounded 24dp top corners)
        LinearLayout lowerBody = a.vertical();
        lowerBody.setTag("detail-lower-sheet");
        GradientDrawable lowerSheetBg = new GradientDrawable();
        lowerSheetBg.setColor(p.bgCanvas);
        float sheetR = a.dp(24);
        lowerSheetBg.setCornerRadii(new float[] {sheetR, sheetR, sheetR, sheetR, 0f, 0f, 0f, 0f});
        lowerBody.setBackground(lowerSheetBg);
        lowerBody.setPadding(a.dp(18), a.dp(18), a.dp(18), a.navigationBarHeight() + a.dp(40));

        // This title belongs to the poster overlay, outside the scrolling detail surface.
        TextView posterTitle = a.text(initialDisplayTitle, 23, Color.WHITE);
        posterTitle.setTag("detail-inline-title");
        posterTitle.setTypeface(null, Typeface.BOLD);
        posterTitle.setGravity(Gravity.CENTER);
        posterTitle.setMaxLines(3);
        posterTitle.setEllipsize(TextUtils.TruncateAt.END);

        // Ratings + Site Badge Row (Custom vector-icon multi-platform rating badges + site pill)
        HorizontalScrollView ratingScroll = new HorizontalScrollView(a);
        ratingScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout ratingRow = a.row();
        ratingRow.setGravity(Gravity.CENTER_VERTICAL);
        ratingScroll.addView(ratingRow);

        final LinearLayout ratingBadgesHost = a.row();
        ratingBadgesHost.setTag("detail-ratings-bar");
        ratingBadgesHost.setGravity(Gravity.CENTER_VERTICAL);
        ratingRow.addView(ratingBadgesHost, new LinearLayout.LayoutParams(-2, -2));

        final TextView siteBadge = a.text(s.name, 11.5f, p.textSecondary);
        siteBadge.setTag("detail-rating-site-badge");
        siteBadge.setTypeface(null, Typeface.BOLD);
        siteBadge.setSingleLine(true);
        siteBadge.setEllipsize(TextUtils.TruncateAt.END);
        siteBadge.setMaxWidth(a.dp(136));
        siteBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        siteBadge.setBackground(MobileTheme.ohosDetailChipBg(a, false, 999f));
        ratingRow.addView(siteBadge);

        final TextView cancelScrapeBadge = a.text("取消刮削", 11.5f, p.textSecondary);
        cancelScrapeBadge.setTag("detail-scrape-cancel");
        cancelScrapeBadge.setContentDescription("一键取消或恢复本片刮削");
        cancelScrapeBadge.setTypeface(null, Typeface.BOLD);
        cancelScrapeBadge.setGravity(Gravity.CENTER);
        cancelScrapeBadge.setMinHeight(a.dp(28));
        cancelScrapeBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        cancelScrapeBadge.setBackground(MobileTheme.ohosDetailChipBg(a, false, 999f));
        cancelScrapeBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams cscbLp = new LinearLayout.LayoutParams(-2, -2);
        cscbLp.rightMargin = a.dp(7);
        ratingRow.addView(cancelScrapeBadge, 0, cscbLp);

        final TextView scrapeBadge = a.text("刮削", 11.5f, p.accent);
        scrapeBadge.setContentDescription("作品刮削与分集校正");
        scrapeBadge.setTypeface(null, Typeface.BOLD);
        scrapeBadge.setGravity(Gravity.CENTER);
        scrapeBadge.setMinHeight(a.dp(28));
        scrapeBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        scrapeBadge.setBackground(MobileTheme.ohosDetailChipBg(a, true, 999f));
        scrapeBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams scbLp = new LinearLayout.LayoutParams(-2, -2);
        scbLp.rightMargin = a.dp(7);
        ratingRow.addView(scrapeBadge, 0, scbLp);
        final org.json.JSONObject[] binding = {null};
        final MobileRatingBadges.State ratingState = new MobileRatingBadges.State();
        final String[] mdblistLookupKey = {""};
        final Runnable[] enrichVerifiedRef = {null};
        final Runnable[] triggerMdblistRef = {null};
        final Runnable[] rerenderRatingsRef = {null};

        final Runnable onOpenTmdbApi =
                () ->
                        MobileSettingsScreen.openTmdbPersonalApiFromDetail(
                                a,
                                () -> {
                                    if (a.isFinishing()
                                            || ticket != a.generation
                                            || a.current != screen) return;
                                    mdblistLookupKey[0] = "";
                                    if (rerenderRatingsRef[0] != null) rerenderRatingsRef[0].run();
                                    if (enrichVerifiedRef[0] != null) enrichVerifiedRef[0].run();
                                });
        final Runnable onOpenMdblistApi =
                () ->
                        MobileRatingBadges.showMdblistApiSheet(
                                a,
                                () -> {
                                    if (a.isFinishing()
                                            || ticket != a.generation
                                            || a.current != screen) return;
                                    mdblistLookupKey[0] = "";
                                    if (rerenderRatingsRef[0] != null) rerenderRatingsRef[0].run();
                                    if (triggerMdblistRef[0] != null) triggerMdblistRef[0].run();
                                });
        final Runnable onRatingPrefsChanged =
                () -> {
                    if (a.isFinishing() || ticket != a.generation || a.current != screen) return;
                    if (rerenderRatingsRef[0] != null) rerenderRatingsRef[0].run();
                    if (triggerMdblistRef[0] != null) triggerMdblistRef[0].run();
                };
        rerenderRatingsRef[0] =
                () -> {
                    if (a.isFinishing() || ticket != a.generation || a.current != screen) return;
                    MobileRatingBadges.renderDetailBar(
                            a,
                            ratingBadgesHost,
                            activeVideoRef[0],
                            ratingState,
                            onOpenTmdbApi,
                            onOpenMdblistApi,
                            onRatingPrefsChanged);
                };

        final Runnable rebindArtworkAndLogo =
                () -> {
                    if (a.isFinishing() || ticket != a.generation || a.current != screen) return;
                    Cms.Video curV = activeVideoRef[0];
                    if (curV == null) return;
                    DetailPostureHost h = hostRef[0];
                    MobilePostureLayout.Spec curSpec =
                            h != null && h.activeSpec != null ? h.activeSpec : initSpec;
                    int titleMaxW =
                            h != null && h.lastTitleMaxWidthPx > 0
                                    ? h.lastTitleMaxWidthPx
                                    : (curSpec != null
                                            ? curSpec.detailHeroTitleMaxWidthPx
                                            : a.dp(280));
                    int titleMaxH =
                            curSpec != null && curSpec.detailHeroTitleMaxHeightPx > 0
                                    ? curSpec.detailHeroTitleMaxHeightPx
                                    : a.dp(80);
                    String mediaType = resolveDetailMediaType(curV);
                    String scrapedWork =
                            binding[0] == null ? "" : safeTrim(binding[0].optString("title", ""));
                    String displayWork = scrapedWork.isEmpty() ? safeTrim(curV.title) : scrapedWork;
                    String displayPoster =
                            binding[0] == null
                                    ? safeTrim(curV.poster)
                                    : binding[0].optString("poster", safeTrim(curV.poster));
                    String yearStr =
                            !activeTmdbYear.isEmpty() ? activeTmdbYear : safeTrim(curV.year);
                    String areaStr =
                            !activeTmdbOriginCountries.isEmpty()
                                    ? activeTmdbOriginCountries
                                    : safeTrim(curV.area);
                    String genreHint =
                            (!activeTmdbGenres.isEmpty() ? activeTmdbGenres + " " : "")
                                    + safeTrim(curV.genre)
                                    + " "
                                    + safeTrim(curV.remarks);
                    final boolean isQaFixture =
                            (curV.poster != null && curV.poster.startsWith("fixture://"))
                                    || (activeSiteRef[0] != null
                                            && "qa_fixture".equals(activeSiteRef[0].key));
                    final boolean curScrapeDisabled =
                            MobileSeriesScrape.isScrapeDisabled(a, activeSiteRef[0], curV);
                    final boolean effectivePrivateArt =
                            a.privateMode || isQaFixture || curScrapeDisabled;
                    InlineDetailSheet activeInlineSheet =
                            (h != null && h.inlineSheetRef != null) ? h.inlineSheetRef[0] : null;
                    if (artisticTitleView != null || activeInlineSheet != null) {
                        MobileClearLogoResolver.LogoRequest logoReq =
                                new MobileClearLogoResolver.LogoRequest(
                                        activeTmdbId,
                                        mediaType,
                                        displayWork,
                                        activeTmdbOriginalTitle,
                                        yearStr,
                                        preferredLanguageForDetail(a),
                                        areaStr,
                                        "",
                                        effectivePrivateArt,
                                        titleMaxW,
                                        titleMaxH);
                        if (artisticTitleView != null) {
                            artisticTitleView.bindWork(a, logoReq, displayWork, genreHint);
                        }
                        if (activeInlineSheet != null) {
                            activeInlineSheet.bindArtisticTitle(a, logoReq, displayWork, genreHint);
                        }
                    }
                    if (immersiveBackdrop != null) {
                        int slotW =
                                h != null && h.lastHeroStageWidthPx > 0
                                        ? h.lastHeroStageWidthPx
                                        : (curSpec != null
                                                ? curSpec.windowWidthPx
                                                : a.windowWidth());
                        int slotH =
                                h != null && h.lastHeroStageHeightPx > 0
                                        ? h.lastHeroStageHeightPx
                                        : (curSpec != null && curSpec.detailHeroHeightPx > 0
                                                ? curSpec.detailHeroHeightPx
                                                : foregroundHeroH);
                        final boolean preferLand =
                                MobileHeroArtworkResolver.shouldPreferLandscapeForSlot(
                                        curSpec != null && curSpec.detailHeroPreferLandscapeArt,
                                        slotW,
                                        slotH);
                        final long artGen = immersiveBackdrop.nextBindGeneration();
                        artworkBinding.begin(artGen, preferLand);
                        final boolean isFixture = isQaFixture;
                        if (!preferLand && !isFixture && feedPortraitToImmersive[0] != null) {
                            feedPortraitToImmersive[0].run();
                        }
                        if (isFixture
                                || preferLand
                                || !activeTmdbBackdropUrl.isEmpty()
                                || isHttpUrl(displayPoster)
                                || !displayWork.isEmpty()) {
                            MobileHeroArtworkResolver.HeroArtRequest artReq =
                                    new MobileHeroArtworkResolver.HeroArtRequest(
                                            activeTmdbId,
                                            mediaType,
                                            displayWork,
                                            yearStr,
                                            displayPoster,
                                            activeTmdbBackdropUrl,
                                            preferLand,
                                            effectivePrivateArt,
                                            slotW,
                                            slotH);
                            MobileHeroArtworkResolver.resolveAsync(
                                    a,
                                    artReq,
                                    art -> {
                                        if (a.isFinishing()
                                                || ticket != a.generation
                                                || a.current != screen) {
                                            return;
                                        }
                                        if (art == null
                                                || !art.isValid()
                                                || !immersiveBackdrop.canAcceptArtwork(
                                                        artGen,
                                                        art.bitmap,
                                                        art.isLandscape,
                                                        preferLand,
                                                        slotW)
                                                || !artworkBinding.accept(artGen, art.isLandscape))
                                            return;
                                        DetailPostureHost liveH = hostRef[0];
                                        MobilePostureLayout.Spec liveS =
                                                liveH != null && liveH.activeSpec != null
                                                        ? liveH.activeSpec
                                                        : curSpec;
                                        boolean reduced =
                                                MobileMotion.isReduced(a)
                                                        || (safeWindowTracker(a) != null
                                                                && safeWindowTracker(a)
                                                                        .currentSnapshot()
                                                                        .reducedMotion);
                                        int dispMode;
                                        int scrimMode;
                                        if (liveS != null && liveS.detailIsTabletop) {
                                            dispMode =
                                                    MobileImmersiveBackdropView
                                                            .MODE_TABLETOP_TOP_MEDIA;
                                            scrimMode = MobileImmersiveBackdropView.SCRIM_NONE;
                                        } else if (liveS != null && liveS.detailIsTwoPane) {
                                            dispMode =
                                                    art.isLandscape
                                                            ? MobileImmersiveBackdropView
                                                                    .MODE_WIDE_LANDSCAPE_16_9
                                                            : MobileImmersiveBackdropView
                                                                    .MODE_FULL_BLEED_PORTRAIT;
                                            if (liveS.detailHeroPreferLandscapeArt
                                                    && !art.isLandscape) {
                                                dispMode =
                                                        MobileImmersiveBackdropView
                                                                .MODE_WIDE_PORTRAIT_AMBIENT_EXTENSION;
                                            }
                                            scrimMode =
                                                    MobileImmersiveBackdropView.SCRIM_BOTTOM_CENTER;
                                        } else if (liveS != null
                                                && liveS.detailHeroPreferLandscapeArt) {
                                            dispMode =
                                                    art.isLandscape
                                                            ? MobileImmersiveBackdropView
                                                                    .MODE_WIDE_LANDSCAPE_16_9
                                                            : MobileImmersiveBackdropView
                                                                    .MODE_WIDE_PORTRAIT_AMBIENT_EXTENSION;
                                            scrimMode =
                                                    MobileImmersiveBackdropView
                                                            .SCRIM_LEFT_NARRATIVE;
                                        } else {
                                            dispMode =
                                                    MobileImmersiveBackdropView
                                                            .MODE_FULL_BLEED_PORTRAIT;
                                            if (liveS.detailHeroPreferLandscapeArt
                                                    && !art.isLandscape) {
                                                dispMode =
                                                        MobileImmersiveBackdropView
                                                                .MODE_WIDE_PORTRAIT_AMBIENT_EXTENSION;
                                            }
                                            scrimMode =
                                                    MobileImmersiveBackdropView.SCRIM_BOTTOM_CENTER;
                                        }
                                        immersiveBackdrop.configureAppearance(
                                                dispMode, scrimMode, p.isDark, p.bgCanvas, reduced);
                                        immersiveBackdrop.setArtwork(
                                                artGen,
                                                art.bitmap,
                                                art.isLandscape,
                                                art.dominantColor,
                                                art.secondaryColor,
                                                art.bottomEdgeColor,
                                                art.highKeyFactor);
                                        if (liveH != null) liveH.syncAmbientRightClearance();
                                        if (backdropView.getPosterBitmap() == null) {
                                            posterHook.applyPosterBitmap(art.bitmap, true);
                                            refreshEpisodeStillBitmaps(a.root, art.bitmap);
                                        }
                                    });
                        } else if (feedPortraitToImmersive[0] != null) {
                            feedPortraitToImmersive[0].run();
                        }
                    }
                };

        feedPortraitToImmersive[0] =
                () -> {
                    if (immersiveBackdrop == null
                            || a.isFinishing()
                            || ticket != a.generation
                            || a.current != screen) {
                        return;
                    }
                    Bitmap bmp = backdropView.getPosterBitmap();
                    if (bmp == null || bmp.isRecycled()) return;
                    DetailPostureHost liveH = hostRef[0];
                    MobilePostureLayout.Spec liveS =
                            liveH != null && liveH.activeSpec != null ? liveH.activeSpec : initSpec;
                    int slotW =
                            liveH != null && liveH.lastHeroStageWidthPx > 0
                                    ? liveH.lastHeroStageWidthPx
                                    : (liveS != null ? liveS.windowWidthPx : a.windowWidth());
                    int slotH =
                            liveH != null && liveH.lastHeroStageHeightPx > 0
                                    ? liveH.lastHeroStageHeightPx
                                    : (liveS != null && liveS.detailHeroHeightPx > 0
                                            ? liveS.detailHeroHeightPx
                                            : foregroundHeroH);
                    boolean preferLand =
                            MobileHeroArtworkResolver.shouldPreferLandscapeForSlot(
                                    liveS != null && liveS.detailHeroPreferLandscapeArt,
                                    slotW,
                                    slotH);
                    long artGen = artworkBinding.previewGeneration();
                    if (preferLand && artGen < 0) return;
                    boolean isLand = bmp.getWidth() > bmp.getHeight() * 1.15f;
                    if (!immersiveBackdrop.canAcceptArtwork(
                            artGen, bmp, isLand, preferLand, slotW)) {
                        return;
                    }
                    int amb = backdropView.getAmbientColor();
                    boolean reduced =
                            MobileMotion.isReduced(a)
                                    || (safeWindowTracker(a) != null
                                            && safeWindowTracker(a)
                                                    .currentSnapshot()
                                                    .reducedMotion);
                    int dispMode;
                    int scrimMode;
                    if (liveS != null && liveS.detailIsTabletop) {
                        dispMode = MobileImmersiveBackdropView.MODE_TABLETOP_TOP_MEDIA;
                        scrimMode = MobileImmersiveBackdropView.SCRIM_NONE;
                    } else if (liveS != null && liveS.detailIsTwoPane) {
                        dispMode =
                                !preferLand
                                        ? MobileImmersiveBackdropView.MODE_FULL_BLEED_PORTRAIT
                                        : (isLand
                                                ? MobileImmersiveBackdropView
                                                        .MODE_WIDE_LANDSCAPE_16_9
                                                : MobileImmersiveBackdropView
                                                        .MODE_WIDE_PORTRAIT_AMBIENT_EXTENSION);
                        scrimMode = MobileImmersiveBackdropView.SCRIM_BOTTOM_CENTER;
                    } else if (preferLand && !isLand) {
                        dispMode = MobileImmersiveBackdropView.MODE_WIDE_PORTRAIT_AMBIENT_EXTENSION;
                        scrimMode = MobileImmersiveBackdropView.SCRIM_LEFT_NARRATIVE;
                    } else {
                        dispMode =
                                isLand
                                        ? MobileImmersiveBackdropView.MODE_WIDE_LANDSCAPE_16_9
                                        : MobileImmersiveBackdropView.MODE_FULL_BLEED_PORTRAIT;
                        scrimMode =
                                liveS != null && !liveS.detailHeroTitleCentered
                                        ? MobileImmersiveBackdropView.SCRIM_LEFT_NARRATIVE
                                        : MobileImmersiveBackdropView.SCRIM_BOTTOM_CENTER;
                    }
                    immersiveBackdrop.configureAppearance(
                            dispMode, scrimMode, p.isDark, p.bgCanvas, reduced);
                    immersiveBackdrop.setArtwork(artGen, bmp, isLand, amb, amb, amb, 0.25f);
                    if (liveH != null) liveH.syncAmbientRightClearance();
                };

        final boolean isOfflineQaFixture =
                (s != null && "qa_fixture".equals(s.key))
                        || (listing.poster != null && listing.poster.startsWith("fixture://"));
        final Runnable[] refreshSynopsisFromTmdb = {null};
        final Runnable triggerMdblistLookup =
                () -> {
                    if (isOfflineQaFixture
                            || a.privateMode
                            || a.isFinishing()
                            || ticket != a.generation
                            || a.current != screen) {
                        return;
                    }
                    if (!TrackingRatingService.hasMdblistKey(a)) return;
                    if (!MobileRatingBadges.isMdblistEnabled(a)
                            && !MobileRatingBadges.isRtEnabled(a)
                            && !MobileRatingBadges.isTmdbEnabled(a)) {
                        return;
                    }
                    final Cms.Video target = activeVideoRef[0];
                    if (target == null) return;
                    final int tmdbIdSnap = activeTmdbId;
                    final boolean isTvSnap =
                            tmdbIdSnap > 0
                                    ? activeTmdbIsTv
                                    : !"movie".equals(resolveDetailMediaType(target));
                    final String yearSnap =
                            !activeTmdbYear.isEmpty() ? activeTmdbYear : safeTrim(target.year);
                    final String origSnap = activeTmdbOriginalTitle;
                    final String mKey =
                            tmdbIdSnap
                                    + "|"
                                    + isTvSnap
                                    + "|"
                                    + safeTrim(target.title)
                                    + "|"
                                    + origSnap
                                    + "|"
                                    + yearSnap;
                    if (mKey.equals(mdblistLookupKey[0])) return;
                    mdblistLookupKey[0] = mKey;
                    TrackingRatingService.lookupMdblistAsync(
                            a,
                            target.title,
                            origSnap,
                            yearSnap,
                            tmdbIdSnap,
                            isTvSnap,
                            mr -> {
                                if (mr == null
                                        || a.isFinishing()
                                        || ticket != a.generation
                                        || a.current != screen
                                        || target != activeVideoRef[0]) {
                                    return;
                                }
                                if (mr.mdblistScore > 0) {
                                    ratingState.mdblistScore = mr.mdblistScore;
                                }
                                if (mr.rottenTomatoes > 0) {
                                    ratingState.rtPercent = mr.rottenTomatoes;
                                }
                                if (mr.rtAudience > 0) ratingState.rtAudience = mr.rtAudience;
                                if (mr.metacritic > 0) ratingState.metacritic = mr.metacritic;
                                if (mr.imdb > 0) ratingState.imdbScore = mr.imdb;
                                if (mr.trakt > 0) ratingState.traktScore = mr.trakt;
                                if (mr.tmdb > 0 && ratingState.tmdbScore <= 0) {
                                    ratingState.tmdbScore = mr.tmdb;
                                }
                                ratingState.mdblistSettled = true;
                                rerenderRatingsRef[0].run();
                            });
                };
        triggerMdblistRef[0] = triggerMdblistLookup;

        final Runnable[] onCanonicalIdentityResolvedRef = {null};
        final String[] autoEpisodeScrapeKey = {""};
        final Runnable enrichVerified =
                () -> {
                    final Cms.Video target = activeVideoRef[0];
                    if (MobileSeriesScrape.isScrapeDisabled(a, activeSiteRef[0], target)) {
                        return;
                    }
                    final org.json.JSONObject activeBindingSnapshot = binding[0];
                    final Runnable triggerKeylessAutoEpisodes =
                            () -> {
                                if (a.isFinishing()
                                        || a.isDestroyed()
                                        || a.privateMode
                                        || isOfflineQaFixture
                                        || ticket != a.generation
                                        || a.current != screen
                                        || target != activeVideoRef[0]
                                        || target == null
                                        || MobileSeriesScrape.isScrapeDisabled(
                                                a, activeSiteRef[0], target)) {
                                    return;
                                }
                                if (binding[0] != null || !activeTmdbEpisodes.isEmpty()) return;
                                String scrapeKey =
                                        (target.id == null ? "" : target.id)
                                                + "|"
                                                + (target.title == null ? "" : target.title);
                                if (scrapeKey.equals(autoEpisodeScrapeKey[0])) return;
                                autoEpisodeScrapeKey[0] = scrapeKey;
                                MobileScrapeDialog.autoScrapeEpisodesKeylessAsync(
                                        a,
                                        target,
                                        eps -> {
                                            if (a.isFinishing()
                                                    || a.isDestroyed()
                                                    || a.privateMode
                                                    || ticket != a.generation
                                                    || a.current != screen
                                                    || binding[0] != activeBindingSnapshot
                                                    || target != activeVideoRef[0]
                                                    || eps == null
                                                    || eps.isEmpty()) {
                                                return;
                                            }
                                            for (java.util.Map.Entry<
                                                            Integer, TmdbService.EpisodeStill>
                                                    e : eps.entrySet()) {
                                                if (!activeTmdbEpisodes.containsKey(e.getKey())) {
                                                    activeTmdbEpisodes.put(
                                                            e.getKey(), e.getValue());
                                                }
                                            }
                                            refreshEpisodeTmdbStills(
                                                    a,
                                                    a.root,
                                                    target.title,
                                                    activeTmdbEpisodes,
                                                    binding[0]);
                                        });
                            };
                    if (TmdbService.isConfigured(a)) {
                        if (!isOfflineQaFixture) {
                            a.ui.postDelayed(
                                    () -> {
                                        if (a.isFinishing()
                                                || a.isDestroyed()
                                                || ticket != a.generation
                                                || a.current != screen
                                                || binding[0] != activeBindingSnapshot
                                                || target != activeVideoRef[0]
                                                || MobileSeriesScrape.isScrapeDisabled(
                                                        a, activeSiteRef[0], target)) {
                                            return;
                                        }
                                        TmdbService.Callback<TmdbService.EnrichedMeta> onMeta =
                                                meta -> {
                                                    if (a.isFinishing()
                                                            || ticket != a.generation
                                                            || a.current != screen
                                                            || binding[0] != activeBindingSnapshot
                                                            || target != activeVideoRef[0]
                                                            || MobileSeriesScrape.isScrapeDisabled(
                                                                    a, activeSiteRef[0], target)) {
                                                        return;
                                                    }
                                                    if (meta == null) {
                                                        ratingState.tmdbSettled = true;
                                                        rerenderRatingsRef[0].run();
                                                        triggerMdblistLookup.run();
                                                        triggerKeylessAutoEpisodes.run();
                                                        return;
                                                    }
                                                    activeTmdbId = meta.tmdbId;
                                                    activeTmdbIsTv = meta.isTv;
                                                    activeTmdbVideoKey =
                                                            tmdbVideoKey(activeSiteRef[0], target);
                                                    activeTmdbOriginalTitle =
                                                            safeTrim(meta.originalTitle);
                                                    activeTmdbOriginalLang =
                                                            safeTrim(meta.originalLanguage);
                                                    activeTmdbOriginCountries =
                                                            meta.originCountries != null
                                                                            && !meta.originCountries
                                                                                    .isEmpty()
                                                                    ? TextUtils.join(
                                                                            ",",
                                                                            meta.originCountries)
                                                                    : "";
                                                    activeTmdbBackdropUrl =
                                                            safeTrim(meta.backdropUrl);
                                                    activeTmdbGenres = safeTrim(meta.genres);
                                                    activeTmdbYear = safeTrim(meta.releaseYear);
                                                    activeTmdbOverview = safeTrim(meta.overview);
                                                    activeTmdbCast = safeTrim(meta.castLine);
                                                    activeTmdbEpisodes.putAll(meta.episodes);
                                                    ratingState.tmdbMeta = meta;
                                                    if (meta.voteAverage > 0) {
                                                        ratingState.tmdbScore = meta.voteAverage;
                                                    }
                                                    ratingState.tmdbSettled = true;
                                                    rerenderRatingsRef[0].run();
                                                    triggerMdblistLookup.run();
                                                    rebindArtworkAndLogo.run();
                                                    refreshEpisodeTmdbStills(
                                                            a,
                                                            a.root,
                                                            target.title,
                                                            activeTmdbEpisodes,
                                                            binding[0]);
                                                    if (meta.episodes.isEmpty()) {
                                                        triggerKeylessAutoEpisodes.run();
                                                    }
                                                    if (refreshSynopsisFromTmdb[0] != null) {
                                                        refreshSynopsisFromTmdb[0].run();
                                                    }
                                                    refreshHeroMeta.run();
                                                    backfillCanonicalIdentity(
                                                            a,
                                                            activeSiteRef[0],
                                                            target,
                                                            WatchHistory.formatTmdbKey(
                                                                    activeTmdbId, activeTmdbIsTv),
                                                            activeDoubanIdForVideo(
                                                                    activeSiteRef[0], target),
                                                            activeTmdbYear);
                                                    if (onCanonicalIdentityResolvedRef[0] != null) {
                                                        onCanonicalIdentityResolvedRef[0].run();
                                                    }
                                                };
                                        if (activeBindingSnapshot != null) {
                                            TmdbService.enrichDetailByBindingAsync(
                                                    a, activeBindingSnapshot, target, onMeta);
                                        } else {
                                            TmdbService.enrichDetailAsync(a, target, onMeta);
                                        }
                                    },
                                    240L);
                        }
                    } else if (!isOfflineQaFixture) {
                        a.ui.postDelayed(
                                () -> {
                                    triggerMdblistLookup.run();
                                    triggerKeylessAutoEpisodes.run();
                                },
                                260L);
                    }
                };
        enrichVerifiedRef[0] = enrichVerified;
        rerenderRatingsRef[0].run();

        if (!isOfflineQaFixture && !a.privateMode) {
            a.ui.postDelayed(
                    () -> {
                        if (a.isFinishing()
                                || a.isDestroyed()
                                || ticket != a.generation
                                || a.current != screen) {
                            return;
                        }
                        String rKey =
                                (listing.title == null ? "" : listing.title)
                                        + "|"
                                        + (listing.year == null ? "" : listing.year);
                        if (!rKey.equals(resolvedRatingKey[0])) {
                            resolvedRatingKey[0] = rKey;
                            ImmersivePoster.resolveMediaRatings(
                                    a,
                                    listing,
                                    ratings -> {
                                        if (a.isFinishing()
                                                || ticket != a.generation
                                                || a.current != screen) return;
                                        if (ratings.douban >= 2.0) {
                                            ratingState.doubanScore = ratings.douban;
                                        }
                                        if (ratings.rtPercent >= 1 && ratingState.rtPercent <= 0) {
                                            ratingState.rtPercent = ratings.rtPercent;
                                        }
                                        if (ratings.hasMetadata()) {
                                            if (!ratings.doubanId.isEmpty()) {
                                                activeDoubanId = ratings.doubanId;
                                                activeDoubanVideoKey =
                                                        tmdbVideoKey(
                                                                activeSiteRef[0],
                                                                activeVideoRef[0]);
                                            }
                                            if (!ratings.year.isEmpty()) {
                                                activeDoubanYear = ratings.year;
                                            }
                                            if (!ratings.countries.isEmpty()) {
                                                activeDoubanCountries = ratings.countries;
                                            }
                                            if (!ratings.genres.isEmpty()) {
                                                activeDoubanGenres = ratings.genres;
                                            }
                                            if (!ratings.category.isEmpty()) {
                                                activeDoubanCategory = ratings.category;
                                            }
                                            refreshHeroMeta.run();
                                            if (!ratings.doubanId.isEmpty()) {
                                                backfillCanonicalIdentity(
                                                        a,
                                                        activeSiteRef[0],
                                                        activeVideoRef[0],
                                                        activeTmdbKeyForVideo(
                                                                activeSiteRef[0],
                                                                activeVideoRef[0]),
                                                        ratings.doubanId,
                                                        ratings.year);
                                                if (onCanonicalIdentityResolvedRef[0] != null) {
                                                    onCanonicalIdentityResolvedRef[0].run();
                                                }
                                            }
                                        }
                                        ratingState.doubanSettled = true;
                                        rerenderRatingsRef[0].run();
                                    });
                        }
                    },
                    260L);
        }

        final LinearLayout playBtnWrap = a.vertical();

        final LinearLayout synopsisWrap = a.vertical();

        final TextView loadingState =
                a.text(
                        MobileCuratedDiscovery.isCuratedSite(s)
                                ? "正在您已添加的订阅源中匹配播放资源…"
                                : "正在加载剧集资源…",
                        13.5f,
                        p.textSecondary);
        loadingState.setTag("detail-loading");
        loadingState.setGravity(Gravity.CENTER);
        loadingState.setPadding(a.dp(4), a.dp(24), a.dp(4), a.dp(16));

        final LinearLayout detailsBody = a.vertical();
        disableClippingCompat(detailsBody);

        final int[] beforeInlineScroll = {0};
        final InlineDetailSheet[] inlineSheet = {null};
        inlineSlot.onDisplayChanged =
                () -> {
                    if (hostRef[0] != null) {
                        hostRef[0].syncInlineDisplayState();
                    }
                };

        // 3. Floating Top Navigation Bar in HarmonyOS Smoked Cinema Glass Style
        // (_OhosDetailGlassButton)
        //    Left: Circular Smoked-Glass Back button
        //    Right: Netdisk QR Scan circle + Favorite stadium capsule (zero duplicate换源 button!)
        final int topGlassInk = 0xFFF8FAFC;
        final float glassElevPx = a.dp(4f);

        LinearLayout topNavRow = a.row();
        topNavRow.setTag("detail-top-nav");
        topNavRow.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout backBtn = new FrameLayout(a);
        backBtn.setTag("detail-back");
        backBtn.setContentDescription("返回");
        backBtn.setBackground(
                MobileTheme.insetControl(
                        a, MobileTheme.ohosDetailTopGlassBg(a, 999f, false), 2, 2));
        UiCompat.setElevation(backBtn, glassElevPx);
        backBtn.setMinimumWidth(minTouchPx);
        backBtn.setMinimumHeight(minTouchPx);
        MobileIcons.IconView backIcon =
                MobileIcons.create(a, MobileIcons.IC_BACK, 19f, topGlassInk);
        backIcon.setStrokeWidthUnits(2.2f);
        backBtn.addView(backIcon, new FrameLayout.LayoutParams(a.dp(19), a.dp(19), Gravity.CENTER));
        MobileMotion.bindTactilePress(backBtn, 0.96f);
        backBtn.setOnClickListener(v -> a.onBackPressed());
        topNavRow.addView(backBtn, new LinearLayout.LayoutParams(minTouchPx, minTouchPx));

        View topSpacer = new View(a);
        topNavRow.addView(topSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        // Detached status holders (live route controls now live inside the unified HarmonyOS Route
        // Deck below)
        final LinearLayout sourceTopPill = null;
        final TextView sourceTopBtn = a.text("", 12f, p.textPrimary);
        final MobileIcons.IconView srcDownIcon =
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_DOWN, 11.5f, p.textSecondary);
        final Runnable[] openRoutePopoverRef = {null};

        // Top-right HarmonyOS Tools Row: [Netdisk QR Scan] + [♡ 收藏 / ♥ 已收藏]
        LinearLayout rightActionPill = a.row();
        rightActionPill.setGravity(Gravity.CENTER_VERTICAL);
        rightActionPill.setMinimumHeight(minTouchPx);
        topNavRow.addView(rightActionPill, new LinearLayout.LayoutParams(-2, minTouchPx));

        final FrameLayout downloadTopBtn = new FrameLayout(a);
        downloadTopBtn.setTag("detail-netdisk-qr");
        downloadTopBtn.setContentDescription("网盘扫码与云盘中心");
        downloadTopBtn.setMinimumWidth(minTouchPx);
        downloadTopBtn.setMinimumHeight(minTouchPx);
        downloadTopBtn.setBackground(
                MobileTheme.insetControl(
                        a, MobileTheme.ohosDetailTopGlassBg(a, 999f, false), 2, 2));
        UiCompat.setElevation(downloadTopBtn, glassElevPx);
        MobileIcons.IconView qrIcon =
                MobileIcons.create(a, MobileIcons.IC_NETDISK, 17.5f, topGlassInk);
        downloadTopBtn.addView(
                qrIcon, new FrameLayout.LayoutParams(a.dp(17.5f), a.dp(17.5f), Gravity.CENTER));
        MobileMotion.bindTactilePress(downloadTopBtn, 0.96f);
        downloadTopBtn.setOnClickListener(v -> AccountPanel.show(a));
        downloadTopBtn.setVisibility(a.privateMode ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(minTouchPx, minTouchPx);
        qrLp.rightMargin = a.dp(8);
        rightActionPill.addView(downloadTopBtn, qrLp);

        final FrameLayout favTopBtn = new FrameLayout(a);
        favTopBtn.setTag("detail-favorite");
        favTopBtn.setMinimumWidth(minTouchPx);
        favTopBtn.setMinimumHeight(minTouchPx);
        favTopBtn.setBackground(
                MobileTheme.insetControl(
                        a, MobileTheme.ohosDetailTopGlassBg(a, 999f, false), 0, 2));
        UiCompat.setElevation(favTopBtn, glassElevPx);
        LinearLayout favInner = a.row();
        favInner.setGravity(Gravity.CENTER);
        favInner.setPadding(a.dp(14), 0, a.dp(15), 0);
        final MobileIcons.IconView favIcon =
                MobileIcons.create(a, MobileIcons.IC_HEART, 17f, topGlassInk);
        LinearLayout.LayoutParams fiLp = new LinearLayout.LayoutParams(a.dp(17), a.dp(17));
        fiLp.rightMargin = a.dp(5.5f);
        favInner.addView(favIcon, fiLp);
        final TextView favTopLabel = a.text("收藏", 13.5f, topGlassInk);
        favTopLabel.setTypeface(null, Typeface.BOLD);
        favTopLabel.setSingleLine(true);
        favInner.addView(favTopLabel, new LinearLayout.LayoutParams(-2, -2));
        favTopBtn.addView(favInner, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));
        MobileMotion.bindTactilePress(favTopBtn, 0.96f);
        rightActionPill.addView(favTopBtn, new LinearLayout.LayoutParams(-2, minTouchPx));

        final DetailPostureHost host =
                new DetailPostureHost(
                        a,
                        ticket,
                        a.root,
                        outerStack,
                        inlineSlot,
                        stageFrame,
                        backdropView,
                        immersiveBackdrop,
                        posterHook,
                        scrollView,
                        secondaryScrollView,
                        mainCol,
                        heroStage,
                        heroCenterCol,
                        artisticTitleView,
                        titleView,
                        pillsRow,
                        lowerBody,
                        ratingScroll,
                        playBtnWrap,
                        synopsisWrap,
                        loadingState,
                        detailsBody,
                        posterTitle,
                        topNavRow,
                        backBtn,
                        sourceTopPill,
                        rightActionPill,
                        downloadTopBtn,
                        favTopBtn,
                        inlineSheet,
                        beforeInlineScroll,
                        activeVideoRef,
                        activeSiteRef,
                        rebindArtworkAndLogo,
                        loadingDetached);
        hostRef[0] = host;
        sActiveHost = new java.lang.ref.WeakReference<>(host);
        host.applyPostureLayout(initSpec);

        if (listing.poster != null
                && !listing.poster.isEmpty()
                && !listing.poster.startsWith("fixture://")) {
            a.poster(listing.poster, posterHook, true);
        }
        if (listing.poster == null || !listing.poster.startsWith("fixture://")) {
            // Defer secondary HD poster scraping briefly so primary detailContent gets uncontested
            // sockets
            a.ui.postDelayed(
                    () -> {
                        if (a.isFinishing()
                                || a.isDestroyed()
                                || ticket != a.generation
                                || a.current != screen) {
                            return;
                        }
                        String pKey =
                                (listing.title == null ? "" : listing.title)
                                        + "|"
                                        + (listing.poster == null ? "" : listing.poster);
                        if (!pKey.equals(resolvedPosterKey[0])) {
                            resolvedPosterKey[0] = pKey;
                            resolveHdPortraitPosterCompat(
                                    a,
                                    listing.title,
                                    listing.year,
                                    listing.actor,
                                    listing.director,
                                    listing.poster,
                                    !a.privateMode,
                                    hdBmp -> {
                                        posterHook.applyPosterBitmap(hdBmp, true);
                                        refreshEpisodeStillBitmaps(a.root, hdBmp);
                                    });
                        }
                    },
                    220L);
        }

        final Runnable syncFavStyle =
                () -> {
                    boolean faved =
                            Favorites.contains(
                                    a.prefs.getString(Prefs.FAVORITES, "[]"),
                                    activeSiteRef[0].key,
                                    activeVideoRef[0].id);
                    favIcon.setIcon(faved ? MobileIcons.IC_HEART_FILLED : MobileIcons.IC_HEART);
                    favIcon.setTint(faved ? 0xFFFF5572 : topGlassInk);
                    favTopLabel.setText(faved ? "已收藏" : "收藏");
                    favTopBtn.setContentDescription(faved ? "取消收藏" : "收藏");
                    favTopBtn.setBackground(
                            MobileTheme.insetControl(
                                    a, MobileTheme.ohosDetailTopGlassBg(a, 999f, faved), 0, 2));
                };
        syncFavStyle.run();
        favTopBtn.setOnClickListener(
                view -> {
                    final Cms.Site targetSite = activeSiteRef[0];
                    final Cms.Video targetVideo = activeVideoRef[0];
                    CloudSyncDialog.toggleFavoriteWithTombstone(
                            a,
                            targetSite.key,
                            targetVideo,
                            faved -> {
                                favIcon.setIcon(
                                        faved ? MobileIcons.IC_HEART_FILLED : MobileIcons.IC_HEART);
                                favIcon.setTint(faved ? 0xFFFF5572 : topGlassInk);
                                favTopLabel.setText(faved ? "已收藏" : "收藏");
                                favTopBtn.setContentDescription(faved ? "取消收藏" : "收藏");
                                favTopBtn.setBackground(
                                        MobileTheme.insetControl(
                                                a,
                                                MobileTheme.ohosDetailTopGlassBg(a, 999f, faved),
                                                0,
                                                2));
                                MobileMotion.popBounce(favIcon);
                                if (faved) {
                                    MobileFavoritePostcard.show(
                                            a,
                                            targetVideo.title,
                                            targetVideo.poster,
                                            MobileFavoritePostcard.peekBitmapFromView(posterHook));
                                } else {
                                    MobileFavoritePostcard.dismissActive();
                                    a.toast("已取消收藏");
                                }
                            });
                });

        final TvSearchContext recoverCtx =
                new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        final boolean[] sameSiteHistoryRetried = {false};
        WatchHistory.Entry initBm = null;
        for (WatchHistory.Entry entry : a.watchHistory()) {
            if (entry != null
                    && Objects.equals(entry.site, s.key)
                    && Objects.equals(entry.id, listing.id)) {
                initBm = entry;
                break;
            }
        }
        if (a.historyFallbackBookmark != null
                && !sameHistoryTitle(a.historyFallbackBookmark.title, listing.title)
                && !(Objects.equals(a.historyFallbackBookmark.site, s.key)
                        && Objects.equals(a.historyFallbackBookmark.id, listing.id))) {
            a.historyFallbackBookmark = null;
        }
        initBm =
                CatalogScreen.preferNewerTvBookmark(
                        a.config == null ? null : a.config.sites,
                        s,
                        initBm,
                        a.historyFallbackBookmark);
        if (initBm == null && a.historyFallbackBookmark != null) {
            initBm = a.historyFallbackBookmark;
        }
        final WatchHistory.Entry openingBookmark = WatchHistory.cloneEntry(initBm);
        final Runnable[] trySameSiteRecoverRef = new Runnable[1];
        final int[] requestedSwitchLineIdx = {-1};
        final Cms.Line[] requestedSwitchLineRef = {null};
        final PrimaryPlayAction[] latestResolvedActionRef = {null};
        final MobileDetailRoutePicker.DetailRouteSession[] routeSessionRef = {null};
        final boolean[] bgMultiSourceStarted = {false};
        final boolean[] autoCrossSourceTriggered = {false};

        final Runnable syncSourceTopPillLabel =
                () -> {
                    if (a.isFinishing() || ticket != a.generation || a.current != screen) return;
                    Cms.Site curS = activeSiteRef[0];
                    Cms.Video curV = activeVideoRef[0];
                    MobileDetailRoutePicker.DetailRouteSession rs = routeSessionRef[0];
                    int matchedSrcCount = rs == null ? 0 : rs.totalMatchedSourcesAllDepots();
                    String baseLabel;
                    if (curV != null
                            && curV.lines != null
                            && !curV.lines.isEmpty()
                            && activeDetailLineIndex >= 0
                            && activeDetailLineIndex < curV.lines.size()) {
                        baseLabel = curV.lines.get(activeDetailLineIndex).name;
                    } else if (curS != null && !MobileCuratedDiscovery.isCuratedSite(curS)) {
                        baseLabel = MobileDetailRoutePicker.cleanSiteDisplayName(curS.name);
                    } else {
                        baseLabel = rs != null && rs.isAnySearching() ? "匹配线路…" : "切换线路";
                    }
                    if (matchedSrcCount > 1) {
                        sourceTopBtn.setText(baseLabel + " · " + matchedSrcCount + "源");
                    } else {
                        sourceTopBtn.setText(baseLabel);
                    }
                    srcDownIcon.setVisibility(View.VISIBLE);
                    View deckSrcCap =
                            a.root == null
                                    ? null
                                    : a.root.findViewWithTag("detail-route-source-caption");
                    if (deckSrcCap instanceof TextView) {
                        ((TextView) deckSrcCap)
                                .setText(
                                        matchedSrcCount > 1
                                                ? ("片源 (" + matchedSrcCount + ")")
                                                : "片源");
                    }
                    View inlineSwitchLbl =
                            a.root == null
                                    ? null
                                    : a.root.findViewWithTag("detail-inline-switch-lbl");
                    if (inlineSwitchLbl instanceof TextView) {
                        if (curS != null && !MobileCuratedDiscovery.isCuratedSite(curS)) {
                            ((TextView) inlineSwitchLbl)
                                    .setText(
                                            MobileDetailRoutePicker.cleanSiteDisplayName(
                                                    curS.name));
                        }
                        inlineSwitchLbl.setContentDescription(
                                matchedSrcCount > 1 ? "切换片源，共" + matchedSrcCount + "个源" : "切换片源");
                    }
                    View deckLinePick =
                            a.root == null ? null : a.root.findViewWithTag("detail-source-picker");
                    if (deckLinePick instanceof TextView
                            && curV != null
                            && curV.lines != null
                            && !curV.lines.isEmpty()
                            && activeDetailLineIndex >= 0
                            && activeDetailLineIndex < curV.lines.size()) {
                        String ln = curV.lines.get(activeDetailLineIndex).name;
                        ((TextView) deckLinePick)
                                .setText((ln == null || ln.trim().isEmpty()) ? "默认线路" : ln.trim());
                    }
                };

        // Populate initial metadata pills from listing
        populateHeroPills(a, pillsRow, listing, 0);

        @SuppressWarnings("unchecked")
        final MainActivity.Done<Cms.Video>[] presentRef = new MainActivity.Done[1];
        MainActivity.Done<Cms.Video> present =
                v -> {
                    final Cms.Site curSite = activeSiteRef[0];
                    String listId = listing.id == null ? "" : listing.id.trim();
                    if (!Cms.Site.isGenericPlaceholderVodId(listId)
                            && (Cms.Site.isGenericPlaceholderVodId(v.id)
                                    || (Cms.Site.looksLikeNetdiskShareId(listId)
                                            && !Cms.Site.looksLikeNetdiskShareId(v.id)))) {
                        v.id = listId;
                    }
                    if (v.poster == null || v.poster.isEmpty()) v.poster = listing.poster;
                    if (isPlaceholderMeta(v.year) && !isPlaceholderMeta(listing.year)) {
                        v.year = listing.year;
                    }
                    if (isPlaceholderMeta(v.area) && !isPlaceholderMeta(listing.area)) {
                        v.area = listing.area;
                    }
                    if (isPlaceholderMeta(v.genre) && !isPlaceholderMeta(listing.genre)) {
                        v.genre = listing.genre;
                    }
                    if (isPlaceholderMeta(v.tag) && !isPlaceholderMeta(listing.tag)) {
                        v.tag = listing.tag;
                    }
                    boolean authoritativeListing =
                            MobileCuratedDiscovery.isCuratedSite(s)
                                    || (curSite != null
                                            && s != null
                                            && !Objects.equals(curSite.key, s.key));
                    v.title =
                            resolveDetailDisplayTitle(listing.title, v.title, authoritativeListing);
                    boolean badLiveDesc = looksLikeLivestreamMetaText(v.description);
                    if (badLiveDesc || v.description == null || v.description.trim().isEmpty()) {
                        String fallbackDesc =
                                listing.description != null
                                                && !listing.description.trim().isEmpty()
                                                && !looksLikeLivestreamMetaText(listing.description)
                                        ? listing.description
                                        : "";
                        if (badLiveDesc || !fallbackDesc.isEmpty()) {
                            v.description = fallbackDesc;
                        }
                    }
                    activeVideoRef[0] = v;
                    syncFavStyle.run();
                    final Runnable refreshBinding =
                            () -> {
                                if (ticket != a.generation
                                        || a.current != screen
                                        || v != activeVideoRef[0]) return;
                                binding[0] = MobileSeriesScrape.load(a, curSite, v);
                                ratingState.tmdbScore = 0.0;
                                ratingState.tmdbMeta = null;
                                ratingState.mdblistScore = 0;
                                ratingState.rtAudience = 0;
                                ratingState.metacritic = 0;
                                ratingState.imdbScore = 0.0;
                                ratingState.traktScore = 0.0;
                                ratingState.tmdbSettled = false;
                                ratingState.mdblistSettled = false;
                                mdblistLookupKey[0] = "";
                                rerenderRatingsRef[0].run();
                                activeTmdbId = 0;
                                activeTmdbVideoKey = tmdbVideoKey(curSite, v);
                                activeDoubanId = WatchHistory.sanitizeDoubanId(v.doubanId);
                                activeDoubanVideoKey =
                                        activeDoubanId.isEmpty() ? "" : tmdbVideoKey(curSite, v);
                                if (binding[0] != null) {
                                    String bp = binding[0].optString("provider", "");
                                    String bid = binding[0].optString("id", "").trim();
                                    String bkind = binding[0].optString("kind", "").trim();
                                    if ("tmdb".equalsIgnoreCase(bp) && bid.matches("[1-9][0-9]*")) {
                                        try {
                                            activeTmdbId = Integer.parseInt(bid);
                                            activeTmdbIsTv = !"movie".equalsIgnoreCase(bkind);
                                        } catch (NumberFormatException ignored) {
                                        }
                                    } else if ("douban".equalsIgnoreCase(bp)) {
                                        String sd = WatchHistory.sanitizeDoubanId(bid);
                                        if (!sd.isEmpty()) {
                                            activeDoubanId = sd;
                                            activeDoubanVideoKey = tmdbVideoKey(curSite, v);
                                        }
                                    }
                                    backfillCanonicalIdentity(
                                            a,
                                            curSite,
                                            v,
                                            activeTmdbKeyForVideo(curSite, v),
                                            activeDoubanIdForVideo(curSite, v),
                                            binding[0].optString("year", v.year));
                                }
                                activeTmdbEpisodes.clear();
                                autoEpisodeScrapeKey[0] = "";
                                activeTmdbOriginalTitle = "";
                                activeTmdbOriginalLang = "";
                                activeTmdbOriginCountries = "";
                                activeTmdbBackdropUrl =
                                        binding[0] == null
                                                ? ""
                                                : safeTrim(binding[0].optString("backdrop", ""));
                                activeTmdbGenres = "";
                                activeTmdbYear =
                                        binding[0] == null ? "" : binding[0].optString("year", "");
                                activeTmdbOverview = "";
                                activeTmdbCast = "";
                                if (binding[0] != null) {
                                    org.json.JSONObject boundStills =
                                            binding[0].optJSONObject("episodeStills");
                                    org.json.JSONObject boundTitles =
                                            binding[0].optJSONObject("episodes");
                                    org.json.JSONObject boundOverviews =
                                            binding[0].optJSONObject("episodeOverviews");
                                    java.util.Set<Integer> epNums = new java.util.LinkedHashSet<>();
                                    for (org.json.JSONObject srcObj :
                                            new org.json.JSONObject[] {
                                                boundTitles, boundOverviews, boundStills
                                            }) {
                                        if (srcObj == null) continue;
                                        java.util.Iterator<String> keys = srcObj.keys();
                                        while (keys.hasNext()) {
                                            try {
                                                int n = Integer.parseInt(keys.next());
                                                if (n > 0) epNums.add(n);
                                            } catch (NumberFormatException ignored) {
                                            }
                                        }
                                    }
                                    for (int epN : epNums) {
                                        String k = String.valueOf(epN);
                                        String epTitle =
                                                boundTitles != null
                                                        ? Cms.optSafeString(boundTitles, k, "")
                                                                .trim()
                                                        : "";
                                        String epOverview =
                                                boundOverviews != null
                                                        ? Cms.optSafeString(boundOverviews, k, "")
                                                                .trim()
                                                        : "";
                                        String stillUrl =
                                                boundStills != null
                                                        ? Cms.optSafeString(boundStills, k, "")
                                                                .trim()
                                                        : "";
                                        if (!epTitle.isEmpty()
                                                || !epOverview.isEmpty()
                                                || !stillUrl.isEmpty()) {
                                            activeTmdbEpisodes.put(
                                                    epN,
                                                    new TmdbService.EpisodeStill(
                                                            epN,
                                                            epTitle,
                                                            epOverview,
                                                            stillUrl,
                                                            "",
                                                            0));
                                        }
                                    }
                                }
                                boolean curDisabled =
                                        MobileSeriesScrape.isScrapeDisabled(a, curSite, v);
                                String scrapedDisplay =
                                        (curDisabled || binding[0] == null)
                                                ? ""
                                                : safeTrim(binding[0].optString("title", ""));
                                String display =
                                        scrapedDisplay.isEmpty() ? v.title : scrapedDisplay;
                                titleView.setText(display);
                                posterTitle.setText(display);
                                syncInlineSheetTitle(inlineSheet[0], display);
                                scrapeBadge.setText(
                                        curDisabled ? "已禁刮削" : (binding[0] == null ? "刮削" : "已绑定"));
                                cancelScrapeBadge.setText(curDisabled ? "恢复刮削" : "取消刮削");
                                cancelScrapeBadge.setTextColor(
                                        curDisabled ? p.accent : p.textSecondary);
                                rebindArtworkAndLogo.run();
                                String cover =
                                        (curDisabled || binding[0] == null)
                                                ? v.poster
                                                : binding[0].optString("poster", v.poster);
                                if (cover != null
                                        && !cover.isEmpty()
                                        && !cover.startsWith("fixture://")
                                        && (curDisabled
                                                || binding[0] != null
                                                || !Objects.equals(cover, listing.poster)))
                                    a.poster(cover, posterHook, true);
                                refreshEpisodeTmdbStills(
                                        a, a.root, v.title, activeTmdbEpisodes, binding[0]);
                                if (!curDisabled) {
                                    enrichVerified.run();
                                }
                            };
                    final Runnable applyScrapeStateRefresh =
                            () -> {
                                if (a.current != screen || ticket != a.generation) return;
                                if (a.inlinePlayer != null && !a.inlinePlayer.isClosed()) {
                                    autoEpisodeScrapeKey[0] = "";
                                    refreshBinding.run();
                                    if (refreshSynopsisFromTmdb[0] != null) {
                                        refreshSynopsisFromTmdb[0].run();
                                    }
                                    View bodyHost =
                                            a.root == null
                                                    ? null
                                                    : a.root.findViewWithTag(
                                                            "detail-episodes-body");
                                    EpisodeSelectionState epState =
                                            bodyHost == null
                                                    ? null
                                                    : SELECTION_STATES.get(bodyHost);
                                    LinearLayout epPanel =
                                            epState != null && epState.panelRef != null
                                                    ? epState.panelRef.get()
                                                    : null;
                                    if (epState != null
                                            && epPanel != null
                                            && UiCompat.isAttached(epPanel)) {
                                        renderMobileEpisodes(
                                                a,
                                                curSite,
                                                v,
                                                epState.lineIndex,
                                                epState.page,
                                                epPanel,
                                                epState.remembered,
                                                epState.discoveredSeasons,
                                                epState.discoveredLabels);
                                    }
                                } else {
                                    MobileDetailScreen.show(a, curSite, v, v);
                                }
                            };
                    scrapeBadge.setVisibility(View.GONE);
                    scrapeBadge.setTag(null);
                    cancelScrapeBadge.setVisibility(View.GONE);
                    if (!a.privateMode
                            && !isOfflineQaFixture
                            && curSite != null
                            && !MobileCuratedDiscovery.isCuratedSite(curSite)) {
                        scrapeBadge.setTag(MobileSeriesScrape.key(a, curSite, v));
                        scrapeBadge.setVisibility(View.VISIBLE);
                        cancelScrapeBadge.setVisibility(View.VISIBLE);
                        scrapeBadge.setOnClickListener(
                                anchor ->
                                        MobileScrapeDialog.show(
                                                a, curSite, v, anchor, applyScrapeStateRefresh));
                        cancelScrapeBadge.setOnClickListener(
                                anchor -> {
                                    boolean nextDisabled =
                                            !MobileSeriesScrape.isScrapeDisabled(a, curSite, v);
                                    MobileSeriesScrape.setScrapeDisabled(
                                            a, curSite, v, nextDisabled);
                                    a.toast(nextDisabled ? "已取消本片刮削，已恢复原始片名与分集列表" : "已恢复本片自动刮削");
                                    applyScrapeStateRefresh.run();
                                });
                    }
                    refreshBinding.run();
                    String pKey =
                            (v.title == null ? "" : v.title)
                                    + "|"
                                    + (v.poster == null ? "" : v.poster);
                    final boolean scrapeDisabledForPoster =
                            MobileSeriesScrape.isScrapeDisabled(a, curSite, v);
                    if (binding[0] == null
                            && (v.poster == null || !v.poster.startsWith("fixture://"))
                            && !pKey.equals(resolvedPosterKey[0])) {
                        resolvedPosterKey[0] = pKey;
                        resolveHdPortraitPosterCompat(
                                a,
                                v.title,
                                v.year,
                                v.actor,
                                v.director,
                                v.poster,
                                !a.privateMode && !scrapeDisabledForPoster,
                                hdBmp -> {
                                    posterHook.applyPosterBitmap(hdBmp, true);
                                    refreshEpisodeStillBitmaps(a.root, hdBmp);
                                });
                    }
                    for (java.util.Iterator<Cms.Line> it = v.lines.iterator(); it.hasNext(); ) {
                        Cms.Line ln = it.next();
                        if (ln == null || ln.episodes == null) {
                            it.remove();
                            continue;
                        }
                        for (java.util.Iterator<Cms.Episode> epIt = ln.episodes.iterator();
                                epIt.hasNext(); ) {
                            Cms.Episode ep = epIt.next();
                            if (ep == null || isPlaceholderEpisodeUrl(ep.url)) {
                                epIt.remove();
                            }
                        }
                        if (ln.episodes.isEmpty()) it.remove();
                    }
                    if (v.lines.isEmpty()
                            && openingBookmark != null
                            && curSite.searchable
                            && !sameSiteHistoryRetried[0]
                            && trySameSiteRecoverRef[0] != null) {
                        trySameSiteRecoverRef[0].run();
                        return;
                    }
                    loadingDetached[0] = true;
                    detachFromParent(loadingState);
                    synopsisWrap.removeAllViews();
                    playBtnWrap.removeAllViews();
                    detailsBody.removeAllViews();
                    PlaybackLineRules.applyToVideo(a, curSite, v);
                    int resolvedSwitchIdx = -1;
                    if (requestedSwitchLineRef[0] != null) {
                        resolvedSwitchIdx = v.lines.indexOf(requestedSwitchLineRef[0]);
                    }
                    if (resolvedSwitchIdx < 0
                            && requestedSwitchLineIdx[0] >= 0
                            && requestedSwitchLineIdx[0] < v.lines.size()) {
                        resolvedSwitchIdx = requestedSwitchLineIdx[0];
                    }
                    final int explicitSwitchIdx = resolvedSwitchIdx;
                    int defaultLineIdx =
                            explicitSwitchIdx >= 0
                                    ? explicitSwitchIdx
                                    : SourcePreferences.lineIndex(a, curSite, v);
                    int firstLineCount =
                            v.lines.isEmpty() ? 0 : v.lines.get(defaultLineIdx).episodes.size();
                    currentHeroEpCount[0] = firstLineCount;
                    populateHeroPills(a, pillsRow, v, firstLineCount);
                    if (routeSessionRef[0] != null && hasPlayableLines(v)) {
                        routeSessionRef[0].seedCurrentSource(curSite, v);
                    }
                    rerenderRatingsRef[0].run();
                    String rKey =
                            (v.title == null ? "" : v.title) + "|" + (v.year == null ? "" : v.year);
                    if (!isOfflineQaFixture
                            && !a.privateMode
                            && !rKey.equals(resolvedRatingKey[0])) {
                        resolvedRatingKey[0] = rKey;
                        ImmersivePoster.resolveMediaRatings(
                                a,
                                v,
                                ratings -> {
                                    if (a.isFinishing()
                                            || ticket != a.generation
                                            || a.current != screen) return;
                                    if (ratings.douban >= 2.0) {
                                        ratingState.doubanScore = ratings.douban;
                                    }
                                    if (ratings.rtPercent >= 1 && ratingState.rtPercent <= 0) {
                                        ratingState.rtPercent = ratings.rtPercent;
                                    }
                                    if (ratings.hasMetadata()) {
                                        if (!ratings.doubanId.isEmpty()) {
                                            activeDoubanId = ratings.doubanId;
                                            activeDoubanVideoKey = tmdbVideoKey(curSite, v);
                                        }
                                        if (!ratings.year.isEmpty()) {
                                            activeDoubanYear = ratings.year;
                                        }
                                        if (!ratings.countries.isEmpty()) {
                                            activeDoubanCountries = ratings.countries;
                                        }
                                        if (!ratings.genres.isEmpty()) {
                                            activeDoubanGenres = ratings.genres;
                                        }
                                        if (!ratings.category.isEmpty()) {
                                            activeDoubanCategory = ratings.category;
                                        }
                                        refreshHeroMeta.run();
                                        if (!ratings.doubanId.isEmpty()) {
                                            backfillCanonicalIdentity(
                                                    a,
                                                    curSite,
                                                    v,
                                                    activeTmdbKeyForVideo(curSite, v),
                                                    ratings.doubanId,
                                                    ratings.year);
                                            if (onCanonicalIdentityResolvedRef[0] != null) {
                                                onCanonicalIdentityResolvedRef[0].run();
                                            }
                                        }
                                    }
                                    ratingState.doubanSettled = true;
                                    rerenderRatingsRef[0].run();
                                });
                    }

                    // Animated Expandable Synopsis Card (borderless bgCard + rotating chevron)
                    final Runnable renderSynopsisCard =
                            () -> {
                                synopsisWrap.removeAllViews();
                                String matchedSynopsis =
                                        binding[0] == null
                                                ? ""
                                                : binding[0].optString("synopsis", "");
                                String primaryDesc =
                                        sanitizeSynopsisText(
                                                !matchedSynopsis.isEmpty()
                                                        ? matchedSynopsis
                                                        : v.description);
                                if (primaryDesc.isEmpty() && !activeTmdbOverview.isEmpty()) {
                                    primaryDesc = sanitizeSynopsisText(activeTmdbOverview);
                                }
                                final String descRaw = primaryDesc;
                                String rawActor =
                                        (v.actor != null && !v.actor.trim().isEmpty())
                                                ? v.actor
                                                : activeTmdbCast;
                                final String castRaw =
                                        (rawActor != null && !rawActor.trim().isEmpty())
                                                ? "演职员：" + sanitizeSynopsisText(rawActor)
                                                : "";
                                if (descRaw.isEmpty() && castRaw.isEmpty()) return;

                                LinearLayout synCard = a.vertical();
                                synCard.setBackground(MobileTheme.ohosDetailCardBg(a, 20f));
                                if (!p.isDark) UiCompat.setElevation(synCard, a.dp(1.5f));
                                synCard.setPadding(a.dp(15), a.dp(13), a.dp(15), a.dp(13));
                                MobileMotion.bindPress(synCard, 0.985f);

                                final boolean tabletLandCastVisible =
                                        hostRef[0] != null
                                                && DetailPostureHost.isTabletLandscapeTwoPane(
                                                        hostRef[0].activeSpec);
                                final TextView descTv =
                                        a.text(
                                                descRaw.isEmpty() ? castRaw : descRaw,
                                                13.5f,
                                                p.textPrimary);
                                descTv.setTag("detail-synopsis-text");
                                descTv.setHorizontallyScrolling(false);
                                descTv.setLineSpacing(a.dp(3.5f), 1f);
                                descTv.setMaxLines(tabletLandCastVisible ? 5 : 3);
                                descTv.setEllipsize(TextUtils.TruncateAt.END);
                                synCard.addView(descTv, new LinearLayout.LayoutParams(-1, -2));

                                final TextView castTv = a.text(castRaw, 12, p.textSecondary);
                                castTv.setTag("detail-cast-text");
                                castTv.setHorizontallyScrolling(false);
                                castTv.setPadding(0, a.dp(8), 0, 0);
                                castTv.setMaxLines(3);
                                castTv.setEllipsize(TextUtils.TruncateAt.END);
                                castTv.setVisibility(
                                        tabletLandCastVisible ? View.VISIBLE : View.GONE);
                                if (!descRaw.isEmpty() && !castRaw.isEmpty()) {
                                    synCard.addView(castTv, new LinearLayout.LayoutParams(-1, -2));
                                }

                                LinearLayout toggleRow = a.row();
                                toggleRow.setGravity(Gravity.CENTER_VERTICAL);
                                toggleRow.setPadding(0, a.dp(7), 0, 0);
                                final TextView toggleHint = a.text("展开简介", 12f, p.accent);
                                toggleHint.setTypeface(null, Typeface.BOLD);
                                toggleRow.addView(toggleHint);
                                final MobileIcons.IconView toggleChevron =
                                        MobileIcons.create(
                                                a, MobileIcons.IC_CHEVRON_DOWN, 12.5f, p.accent);
                                LinearLayout.LayoutParams tcLp =
                                        new LinearLayout.LayoutParams(a.dp(12.5f), a.dp(12.5f));
                                tcLp.leftMargin = a.dp(4);
                                toggleRow.addView(toggleChevron, tcLp);
                                View toggleSpacer = new View(a);
                                toggleRow.addView(
                                        toggleSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
                                final TextView sheetBtn = a.text("弹窗全文", 11.5f, p.textSecondary);
                                sheetBtn.setTag("detail-synopsis-sheet-btn");
                                sheetBtn.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
                                sheetBtn.setBackground(MobileTheme.pillBg(a, false, 999));
                                sheetBtn.setVisibility(
                                        descRaw.length() > 72 || !castRaw.isEmpty()
                                                ? View.VISIBLE
                                                : View.GONE);
                                sheetBtn.setOnClickListener(
                                        sv -> {
                                            String fullMsg =
                                                    DetailScreen.buildFullSynopsisMessage(v);
                                            if ((fullMsg == null || fullMsg.trim().isEmpty())
                                                    && (!descRaw.isEmpty() || !castRaw.isEmpty())) {
                                                fullMsg =
                                                        descRaw.isEmpty()
                                                                ? castRaw
                                                                : (castRaw.isEmpty()
                                                                        ? descRaw
                                                                        : (descRaw + "\n\n"
                                                                                + castRaw));
                                            }
                                            showSynopsisBottomSheet(
                                                    a,
                                                    v.title,
                                                    buildSynopsisMetaSubtitle(v),
                                                    fullMsg);
                                        });
                                toggleRow.addView(sheetBtn, new LinearLayout.LayoutParams(-2, -2));
                                synCard.addView(toggleRow, new LinearLayout.LayoutParams(-1, -2));

                                final boolean[] expanded = {false};
                                synCard.setOnClickListener(
                                        view -> {
                                            boolean keepCastVisible =
                                                    hostRef[0] != null
                                                            && DetailPostureHost
                                                                    .isTabletLandscapeTwoPane(
                                                                            hostRef[0].activeSpec);
                                            expanded[0] = !expanded[0];
                                            if (expanded[0]) {
                                                descTv.setMaxLines(Integer.MAX_VALUE);
                                                descTv.setEllipsize(null);
                                                castTv.setMaxLines(Integer.MAX_VALUE);
                                                castTv.setEllipsize(null);
                                            } else {
                                                descTv.setMaxLines(keepCastVisible ? 5 : 3);
                                                descTv.setEllipsize(TextUtils.TruncateAt.END);
                                                castTv.setMaxLines(3);
                                                castTv.setEllipsize(TextUtils.TruncateAt.END);
                                            }
                                            MobileMotion.crossfadeText(
                                                    toggleHint, expanded[0] ? "收起简介" : "展开简介");
                                            float targetRot = expanded[0] ? 180f : 0f;
                                            if (MobileMotion.isReduced(a)) {
                                                toggleChevron.setRotation(targetRot);
                                            } else {
                                                toggleChevron
                                                        .animate()
                                                        .rotation(targetRot)
                                                        .setDuration(MotionTokens.DURATION_FAST_MS)
                                                        .setInterpolator(
                                                                MotionTokens
                                                                        .createStandardInterpolator())
                                                        .start();
                                            }
                                            if (!descRaw.isEmpty() && !castRaw.isEmpty()) {
                                                if (keepCastVisible) {
                                                    castTv.setVisibility(View.VISIBLE);
                                                } else {
                                                    MobileMotion.animateExpandCollapse(
                                                            castTv, expanded[0]);
                                                }
                                            }
                                        });
                                synopsisWrap.addView(
                                        synCard, new LinearLayout.LayoutParams(-1, -2));
                            };
                    refreshSynopsisFromTmdb[0] =
                            () -> {
                                String curCmsDesc = sanitizeSynopsisText(v.description);
                                String curBoundDesc =
                                        binding[0] == null
                                                ? ""
                                                : sanitizeSynopsisText(
                                                        binding[0].optString("synopsis", ""));
                                if (curCmsDesc.isEmpty() && curBoundDesc.isEmpty()) {
                                    renderSynopsisCard.run();
                                }
                            };
                    renderSynopsisCard.run();

                    if (v.lines.isEmpty()) {
                        // Preserve any fetched catalog/playlist metadata onto listing before
                        // auto-resolving real playable sources from the user's subscriptions.
                        if (v.description != null && !v.description.trim().isEmpty()) {
                            listing.description = v.description;
                        }
                        if (v.actor != null && !v.actor.trim().isEmpty()) listing.actor = v.actor;
                        if (v.director != null && !v.director.trim().isEmpty()) {
                            listing.director = v.director;
                        }
                        if (v.poster != null && !v.poster.trim().isEmpty()) {
                            listing.poster = v.poster;
                        }
                        if (!isPlaceholderMeta(v.year)) listing.year = v.year;
                        if (!isPlaceholderMeta(v.area)) listing.area = v.area;
                        if (!isPlaceholderMeta(v.genre)) listing.genre = v.genre;
                        if (v.doubanId != null && !v.doubanId.trim().isEmpty()) {
                            listing.doubanId = v.doubanId;
                        }
                        srcDownIcon.setVisibility(View.VISIBLE);
                        if (!autoCrossSourceTriggered[0]
                                && shouldAutoResolveAlternateSourcesForEmptyDetail(
                                        curSite, v, null)) {
                            autoCrossSourceTriggered[0] = true;
                            bgMultiSourceStarted[0] = true;
                            attachLoadingStateInDetailsBody(
                                    loadingState, detailsBody, loadingDetached);
                            loadingState.setText("当前片单暂无播放地址，正在从其他订阅源匹配《" + v.title + "》…");
                            sourceTopBtn.setText("匹配线路…");
                            resolveCuratedFromUserSources(
                                    a,
                                    v,
                                    activeSiteRef,
                                    siteBadge,
                                    sourceTopBtn,
                                    syncFavStyle,
                                    playBtnWrap,
                                    loadingState,
                                    detailsBody,
                                    presentRef[0],
                                    curSite != null ? curSite.key : null);
                            return;
                        }
                        sourceTopBtn.setText(curSite.name);
                        TextView empty = a.text("暂未获取到可播放的剧集资源", 14, p.textSecondary);
                        empty.setGravity(Gravity.CENTER);
                        empty.setPadding(a.dp(4), a.dp(20), a.dp(4), a.dp(20));
                        detailsBody.addView(empty, new LinearLayout.LayoutParams(-1, -2));
                        return;
                    }

                    final boolean crossSourceMergeEnabled = CrossSourceHistoryMerger.isEnabled(a);
                    String resolvedTmdbKeyForLookup =
                            CrossSourceHistoryMerger.resolveTmdbKey(
                                    a, curSite, v, activeTmdbId, activeTmdbIsTv);
                    String resolvedDoubanIdForLookup =
                            CrossSourceHistoryMerger.resolveDoubanId(
                                    a, curSite, v, activeDoubanIdForVideo(curSite, v));
                    String resolvedYearForLookup = activeMediaYearForVideo(curSite, v);
                    CrossSourceHistoryMerger.BookmarkMatchResult mergedBmResult =
                            CrossSourceHistoryMerger.findBestBookmarkForVideo(
                                    a.watchHistory(),
                                    curSite,
                                    v,
                                    resolvedTmdbKeyForLookup,
                                    resolvedDoubanIdForLookup,
                                    resolvedYearForLookup,
                                    crossSourceMergeEnabled);
                    WatchHistory.Entry bookmark =
                            mergedBmResult != null ? mergedBmResult.bookmark : null;
                    bookmark =
                            CatalogScreen.preferNewerTvBookmark(
                                    a.config == null ? null : a.config.sites,
                                    curSite,
                                    bookmark,
                                    a.historyFallbackBookmark);
                    if (a.historyFallbackBookmark != null) {
                        boolean fbMatches =
                                (Objects.equals(a.historyFallbackBookmark.site, curSite.key)
                                                && (Objects.equals(
                                                                a.historyFallbackBookmark.id, v.id)
                                                        || sameSiteHistoryRetried[0]))
                                        || sameHistoryTitle(
                                                a.historyFallbackBookmark.title, v.title)
                                        || (crossSourceMergeEnabled
                                                && CrossSourceHistoryMerger.matchKind(
                                                                CrossSourceHistoryMerger
                                                                        .extractIdentity(
                                                                                curSite,
                                                                                v,
                                                                                resolvedTmdbKeyForLookup,
                                                                                resolvedDoubanIdForLookup,
                                                                                resolvedYearForLookup),
                                                                CrossSourceHistoryMerger
                                                                        .extractIdentity(
                                                                                a.historyFallbackBookmark))
                                                        > CrossSourceHistoryMerger.MATCH_NONE);
                        if (fbMatches
                                && (bookmark == null
                                        || a.historyFallbackBookmark.updated > bookmark.updated)) {
                            bookmark = WatchHistory.cloneEntry(a.historyFallbackBookmark);
                        }
                    }
                    if (bookmark == null
                            && openingBookmark != null
                            && (Objects.equals(openingBookmark.site, curSite.key)
                                    || sameHistoryTitle(openingBookmark.title, v.title))) {
                        bookmark = openingBookmark;
                    }
                    final WatchHistory.Entry remembered = bookmark;
                    final boolean rememberedFromCrossSource =
                            remembered != null && !Objects.equals(remembered.site, curSite.key);

                    // Reset per-presentation user-selection state so a vanished original drive
                    // prompts re-selection until the user explicitly chooses another line/episode.
                    resetDetailSelectionState();

                    // Full-Width Accent Stadium Play Button
                    final boolean presentAiUnlocked = !a.isTvDevice() && AiBetaGate.isUnlocked(a);
                    final int presentStoredCleanMode =
                            !a.isTvDevice()
                                    ? a.mobilePrefs().getInt(Prefs.EPISODE_CLEAN_MODE, 0)
                                    : 0;
                    SeasonMeta curSeason = parseSeasonMeta(v.title);
                    PrimaryPlayAction resolvedAction;
                    if (explicitSwitchIdx >= 0) {
                        Cms.Line explicitLine = v.lines.get(explicitSwitchIdx);
                        boolean sameBookmarkLine =
                                remembered != null
                                        && !rememberedFromCrossSource
                                        && HistoryResumeMatcher.isSameBookmarkLine(
                                                explicitLine, remembered);
                        if (rememberedFromCrossSource
                                || (!sameBookmarkLine && crossSourceMergeEnabled)) {
                            resolvedAction =
                                    resolveCrossSourcePlayAction(
                                            a,
                                            curSite,
                                            v,
                                            defaultLineIdx,
                                            remembered,
                                            true,
                                            explicitLine,
                                            -1,
                                            false,
                                            presentAiUnlocked,
                                            presentStoredCleanMode);
                        } else {
                            int matchedSameIdx =
                                    sameBookmarkLine
                                            ? Math.max(
                                                    0,
                                                    HistoryResumeMatcher.findMatchedEpisodeIndex(
                                                            explicitLine, remembered))
                                            : 0;
                            resolvedAction =
                                    resolvePrimaryPlayAction(
                                            v,
                                            explicitSwitchIdx,
                                            remembered,
                                            true,
                                            explicitLine,
                                            matchedSameIdx,
                                            false,
                                            presentAiUnlocked,
                                            presentStoredCleanMode);
                        }
                    } else if (rememberedFromCrossSource) {
                        resolvedAction =
                                resolveCrossSourcePlayAction(
                                        a,
                                        curSite,
                                        v,
                                        defaultLineIdx,
                                        remembered,
                                        false,
                                        null,
                                        -1,
                                        false,
                                        presentAiUnlocked,
                                        presentStoredCleanMode);
                    } else {
                        resolvedAction =
                                resolvePrimaryPlayAction(
                                        v,
                                        defaultLineIdx,
                                        remembered,
                                        false,
                                        null,
                                        -1,
                                        presentAiUnlocked,
                                        presentStoredCleanMode);
                    }
                    final PrimaryPlayAction initialPlayAction = resolvedAction;
                    latestResolvedActionRef[0] = initialPlayAction;
                    final boolean actionMatchedBookmark;
                    if (remembered == null
                            || initialPlayAction.requiresReselection
                            || initialPlayAction.line == null
                            || initialPlayAction.episode == null) {
                        actionMatchedBookmark = false;
                    } else if (rememberedFromCrossSource) {
                        HistoryResumeMatcher.EpisodeMatch cm =
                                HistoryResumeMatcher.matchEpisodeOnSpecificLine(
                                        v, initialPlayAction.line, remembered, true);
                        actionMatchedBookmark =
                                cm != null && cm.episode == initialPlayAction.episode;
                    } else if (HistoryResumeMatcher.isSameBookmarkLine(
                            initialPlayAction.line, remembered)) {
                        actionMatchedBookmark =
                                HistoryResumeMatcher.matchesBookmarkSelection(
                                        initialPlayAction.line,
                                        initialPlayAction.episode,
                                        initialPlayAction.episodeIndex,
                                        remembered);
                    } else if (explicitSwitchIdx >= 0 && crossSourceMergeEnabled) {
                        HistoryResumeMatcher.EpisodeMatch cm =
                                HistoryResumeMatcher.matchEpisodeOnSpecificLine(
                                        v, initialPlayAction.line, remembered, true);
                        actionMatchedBookmark =
                                cm != null && cm.episode == initialPlayAction.episode;
                    } else {
                        actionMatchedBookmark = false;
                    }
                    int remEpNum =
                            remembered != null && remembered.index >= 0 ? remembered.index + 1 : 1;
                    String remDisplayLine = remembered != null ? remembered.line : "";
                    if (actionMatchedBookmark && initialPlayAction.line != null) {
                        remEpNum = initialPlayAction.episodeIndex + 1;
                        if ((rememberedFromCrossSource
                                        || HistoryResumeMatcher.isSameBookmarkLine(
                                                initialPlayAction.line, remembered))
                                && initialPlayAction.line.name != null
                                && !initialPlayAction.line.name.isEmpty()) {
                            remDisplayLine = initialPlayAction.line.name;
                        }
                    }

                    final Button playBtn = new Button(a);
                    playBtn.setTag("detail-play");
                    playBtn.setAllCaps(false);
                    playBtn.setMaxLines(1);
                    playBtn.setSingleLine(true);
                    playBtn.setEllipsize(TextUtils.TruncateAt.END);
                    playBtn.setGravity(Gravity.CENTER);
                    playBtn.setIncludeFontPadding(false);
                    playBtn.setTextSize(15.5f);
                    playBtn.setTypeface(null, Typeface.BOLD);
                    playBtn.setTextColor(p.accentOnFill);
                    playBtn.setBackground(MobileTheme.ohosDetailPrimaryPlayBg(a));
                    playBtn.setPadding(a.dp(18), 0, a.dp(18), 0);
                    UiCompat.setElevation(playBtn, a.dp(3f));
                    MobileMotion.bindTactilePress(playBtn, 0.96f);
                    bindPrimaryPlayButton(
                            a,
                            curSite,
                            v,
                            playBtn,
                            initialPlayAction,
                            rememberedFromCrossSource && actionMatchedBookmark);
                    int playBtnH = Math.max(a.dp(50), resolveLiveMinTouchPx(a));
                    playBtn.setMinimumHeight(playBtnH);

                    // HarmonyOS _ohosDetailActions Primary Action Row: [▶ 播放 / 继续播放] + [⬇ 下载]
                    LinearLayout actionRow = a.row();
                    actionRow.setTag("detail-primary-actions-row");
                    actionRow.setGravity(Gravity.CENTER_VERTICAL);
                    actionRow.addView(playBtn, new LinearLayout.LayoutParams(0, playBtnH, 1f));

                    if (!a.privateMode) {
                        LinearLayout heroDownloadBtn = a.row();
                        heroDownloadBtn.setTag("episodes-download");
                        heroDownloadBtn.setContentDescription("下载剧集");
                        heroDownloadBtn.setGravity(Gravity.CENTER);
                        heroDownloadBtn.setMinimumHeight(playBtnH);
                        heroDownloadBtn.setMinimumWidth(playBtnH);
                        heroDownloadBtn.setPadding(a.dp(16), 0, a.dp(16), 0);
                        heroDownloadBtn.setBackground(MobileTheme.ohosDetailSecondaryActionBg(a));
                        MobileIcons.IconView dlIc =
                                MobileIcons.create(
                                        a, MobileIcons.IC_DOWNLOAD, 16.5f, p.textPrimary);
                        LinearLayout.LayoutParams dlIcLp =
                                new LinearLayout.LayoutParams(a.dp(16.5f), a.dp(16.5f));
                        dlIcLp.rightMargin = a.dp(6);
                        heroDownloadBtn.addView(dlIc, dlIcLp);
                        TextView dlLbl = a.text("下载", 14f, p.textPrimary);
                        dlLbl.setTypeface(null, Typeface.BOLD);
                        dlLbl.setSingleLine(true);
                        heroDownloadBtn.addView(dlLbl);
                        MobileMotion.bindTactilePress(heroDownloadBtn, 0.96f);
                        heroDownloadBtn.setOnClickListener(dv -> a.toast("正在加载剧集列表，请稍候…"));
                        LinearLayout.LayoutParams dlBtnLp =
                                new LinearLayout.LayoutParams(-2, playBtnH);
                        dlBtnLp.leftMargin = a.dp(10);
                        actionRow.addView(heroDownloadBtn, dlBtnLp);
                    }
                    playBtnWrap.addView(actionRow, new LinearLayout.LayoutParams(-1, -2));

                    final TextView[] bmInfoRef = {null};
                    if (remembered != null
                            && (!rememberedFromCrossSource || actionMatchedBookmark)) {
                        String bmEpTitle =
                                formatPlayEpisodeLabel(
                                        actionMatchedBookmark && initialPlayAction.episode != null
                                                ? initialPlayAction.episode.name
                                                : remembered.episode,
                                        remEpNum,
                                        presentAiUnlocked,
                                        presentStoredCleanMode);
                        String bmSummary;
                        if (rememberedFromCrossSource) {
                            String originName =
                                    CrossSourceHistoryMerger.resolveSiteDisplayName(
                                            a.config != null ? a.config.sites : null,
                                            remembered.site);
                            int showPos = initialPlayAction.resumePositionMs;
                            bmSummary =
                                    showPos > 0
                                            ? "已同步跨源进度 ["
                                                    + bmEpTitle
                                                    + "] 至 "
                                                    + PlaybackController.formatTime(showPos)
                                                    + (originName.isEmpty()
                                                            ? ""
                                                            : (" · 来源：" + originName))
                                            : "已同步跨源进度 ["
                                                    + bmEpTitle
                                                    + "]"
                                                    + (originName.isEmpty()
                                                            ? ""
                                                            : (" · 来源：" + originName));
                        } else {
                            bmSummary =
                                    remembered.position > 0
                                            ? "已观看 ["
                                                    + bmEpTitle
                                                    + "] 至 "
                                                    + PlaybackController.formatTime(
                                                            remembered.position)
                                                    + " · 线路："
                                                    + remDisplayLine
                                            : "已观看 [" + bmEpTitle + "] · 线路：" + remDisplayLine;
                            if (initialPlayAction.requiresReselection) {
                                bmSummary = bmSummary + "（原线路或集数已变更，请在下方重选）";
                            }
                        }
                        TextView bmInfo = a.text(bmSummary, 12, p.textSecondary);
                        bmInfo.setTag("detail-history-summary");
                        bmInfo.setSingleLine(true);
                        bmInfo.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                        bmInfo.setGravity(Gravity.CENTER);
                        bmInfo.setPadding(a.dp(8), a.dp(8), a.dp(8), 0);
                        playBtnWrap.addView(bmInfo, new LinearLayout.LayoutParams(-1, -2));
                        bmInfoRef[0] = bmInfo;
                    }

                    // Late-resolved TMDB/Douban alias match: if the initial render didn't have a
                    // cross-source bookmark yet (e.g. English vs Chinese title across sources),
                    // dynamically surface the newly matched cross-source progress once TMDB/Douban
                    // finishes resolving.
                    final long initialBookmarkUpdated =
                            (remembered != null
                                            && (!rememberedFromCrossSource
                                                    || actionMatchedBookmark))
                                    ? remembered.updated
                                    : 0L;
                    onCanonicalIdentityResolvedRef[0] =
                            () -> {
                                if (!CrossSourceHistoryMerger.isEnabled(a)
                                        || a.isFinishing()
                                        || ticket != a.generation
                                        || a.current != screen
                                        || v != activeVideoRef[0]
                                        || userSelectedDetailTarget
                                        || (a.inlinePlayer != null
                                                && !isInlinePlayerClosed(a.inlinePlayer))) {
                                    return;
                                }
                                String lateTmdb =
                                        CrossSourceHistoryMerger.resolveTmdbKey(
                                                a, curSite, v, activeTmdbId, activeTmdbIsTv);
                                String lateDouban =
                                        CrossSourceHistoryMerger.resolveDoubanId(
                                                a, curSite, v, activeDoubanIdForVideo(curSite, v));
                                String lateYear = activeMediaYearForVideo(curSite, v);
                                CrossSourceHistoryMerger.BookmarkMatchResult lateRes =
                                        CrossSourceHistoryMerger.findBestBookmarkForVideo(
                                                a.watchHistory(),
                                                curSite,
                                                v,
                                                lateTmdb,
                                                lateDouban,
                                                lateYear,
                                                true);
                                if (lateRes == null
                                        || !lateRes.fromCrossSource
                                        || lateRes.bookmark == null
                                        || lateRes.bookmark.updated <= initialBookmarkUpdated) {
                                    return;
                                }
                                Cms.Video playableLate =
                                        MobileDetailRoutePicker.filterPlayableLinesView(
                                                a, curSite, v);
                                HistoryResumeMatcher.EpisodeMatch lateMatch =
                                        playableLate != null && !playableLate.lines.isEmpty()
                                                ? HistoryResumeMatcher.matchEpisodeForFailover(
                                                        playableLate, lateRes.bookmark)
                                                : HistoryResumeMatcher.matchEpisodeForFailover(
                                                        v, lateRes.bookmark);
                                if (lateMatch == null
                                        || lateMatch.line == null
                                        || lateMatch.episode == null) {
                                    return;
                                }
                                int epIdx =
                                        lateMatch.line.episodes != null
                                                ? Math.max(
                                                        0,
                                                        lateMatch.line.episodes.indexOf(
                                                                lateMatch.episode))
                                                : 0;
                                int resumePos =
                                        HistoryResumeMatcher.resolveFailoverResumePositionMs(
                                                lateMatch, lateRes.bookmark);
                                String epLbl =
                                        formatPlayEpisodeLabel(
                                                lateMatch.episode.name,
                                                epIdx + 1,
                                                presentAiUnlocked,
                                                presentStoredCleanMode);
                                PrimaryPlayAction lateAction =
                                        new PrimaryPlayAction(
                                                false,
                                                epLbl,
                                                lateMatch.line,
                                                lateMatch.episode,
                                                epIdx,
                                                resumePos);
                                latestResolvedActionRef[0] = lateAction;
                                bindPrimaryPlayButton(a, curSite, v, playBtn, lateAction, true);
                                String originName =
                                        CrossSourceHistoryMerger.resolveSiteDisplayName(
                                                a.config != null ? a.config.sites : null,
                                                lateRes.bookmark.site);
                                String viaTag =
                                        CrossSourceHistoryMerger.matchBadgeLabel(lateRes.matchKind);
                                String lateSummary =
                                        resumePos > 0
                                                ? "已通过 "
                                                        + viaTag
                                                        + " 同步跨源进度 ["
                                                        + epLbl
                                                        + "] 至 "
                                                        + PlaybackController.formatTime(resumePos)
                                                        + (originName.isEmpty()
                                                                ? ""
                                                                : (" · 来源：" + originName))
                                                : "已通过 "
                                                        + viaTag
                                                        + " 同步跨源进度 ["
                                                        + epLbl
                                                        + "]"
                                                        + (originName.isEmpty()
                                                                ? ""
                                                                : (" · 来源：" + originName));
                                if (bmInfoRef[0] == null) {
                                    TextView bmInfo = a.text(lateSummary, 12, p.textSecondary);
                                    bmInfo.setTag("detail-history-summary");
                                    bmInfo.setSingleLine(true);
                                    bmInfo.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                                    bmInfo.setGravity(Gravity.CENTER);
                                    bmInfo.setPadding(a.dp(8), a.dp(8), a.dp(8), 0);
                                    playBtnWrap.addView(
                                            bmInfo, new LinearLayout.LayoutParams(-1, -2));
                                    bmInfoRef[0] = bmInfo;
                                } else {
                                    bmInfoRef[0].setText(lateSummary);
                                }
                            };

                    int initLine = defaultLineIdx, initPage = 0;
                    if (explicitSwitchIdx >= 0 && explicitSwitchIdx < v.lines.size()) {
                        initLine = explicitSwitchIdx;
                        requestedSwitchLineIdx[0] = -1;
                        requestedSwitchLineRef[0] = null;
                        userSelectedDetailTarget = true;
                        userExplicitlySwitchedLine = true;
                        Cms.Line swLine = v.lines.get(initLine);
                        selectedEpisodeLine = swLine.name;
                        selectedEpisodeLineId = swLine.lineId();
                        selectedEpisodeLineIndex = initLine;
                        if (initialPlayAction.line == swLine && !swLine.episodes.isEmpty()) {
                            int remIdx = Math.max(0, initialPlayAction.episodeIndex);
                            initPage =
                                    (activeVideoDescending
                                                    ? swLine.episodes.size() - 1 - remIdx
                                                    : remIdx)
                                            / 50;
                        }
                    } else {
                        requestedSwitchLineIdx[0] = -1;
                        requestedSwitchLineRef[0] = null;
                        if (actionMatchedBookmark && initialPlayAction.line != null) {
                            int matchedIdx = v.lines.indexOf(initialPlayAction.line);
                            if (matchedIdx >= 0) {
                                initLine = matchedIdx;
                                int remIdx = Math.max(0, initialPlayAction.episodeIndex);
                                initPage =
                                        (activeVideoDescending
                                                        ? initialPlayAction.line.episodes.size()
                                                                - 1
                                                                - remIdx
                                                        : remIdx)
                                                / 50;
                            }
                        }
                    }

                    LinearLayout episodePanel = a.vertical();
                    episodePanel.setTag("detail-episodes");
                    detailsBody.addView(episodePanel, new LinearLayout.LayoutParams(-1, -2));

                    final Map<Integer, Cms.Video> discoveredSeasons = new TreeMap<>();
                    final Map<Integer, String> discoveredLabels = new TreeMap<>();
                    discoveredSeasons.put(curSeason.seasonNumber, v);
                    discoveredLabels.put(curSeason.seasonNumber, curSeason.seasonLabel);

                    renderMobileEpisodes(
                            a,
                            curSite,
                            v,
                            initLine,
                            initPage,
                            episodePanel,
                            remembered,
                            discoveredSeasons,
                            discoveredLabels);
                    syncSourceTopPillLabel.run();
                    if (!bgMultiSourceStarted[0]
                            && !isOfflineQaFixture
                            && routeSessionRef[0] != null) {
                        bgMultiSourceStarted[0] = true;
                        final MobileDetailRoutePicker.DetailRouteSession bgSession =
                                routeSessionRef[0];
                        if (MobileCuratedDiscovery.isCuratedSite(curSite) || !hasPlayableLines(v)) {
                            a.ui.postDelayed(
                                    () -> {
                                        if (a.isFinishing()
                                                || ticket != a.generation
                                                || a.current != screen) return;
                                        bgSession.startStreamingDepot(
                                                bgSession.activeDepotId(), false, false, null);
                                    },
                                    450L);
                        } else {
                            // Already-playable non-curated source: hydrate warm in-memory route
                            // matches in O(1) without launching a background multi-source spider
                            // storm; full depot streaming starts lazily on demand when opening the
                            // route switcher popover.
                            bgSession.hydrateCachedOnly(bgSession.activeDepotId());
                        }
                    }
                    populateRelatedSeasons(
                            a,
                            curSite,
                            v,
                            episodePanel,
                            initLine,
                            initPage,
                            remembered,
                            discoveredSeasons,
                            discoveredLabels);
                };
        presentRef[0] = present;

        final Runnable showUnavailableFallback =
                () -> {
                    if (openingBookmark != null
                            && !a.historyFallbackInFlight
                            && CatalogScreen.hasAlternativeHistorySources(a, s.key)) {
                        if (!a.isTvDevice()) {
                            ensureLoadingStateVisible(loadingState, detailsBody, loadingDetached);
                            loadingState.setText("原片源暂不可用，正在从当前订阅匹配《" + listing.title + "》…");
                            resolveCuratedFromUserSources(
                                    a,
                                    listing,
                                    activeSiteRef,
                                    siteBadge,
                                    sourceTopBtn,
                                    syncFavStyle,
                                    playBtnWrap,
                                    loadingState,
                                    detailsBody,
                                    present,
                                    s.key);
                            return;
                        }
                        a.historyFallbackBookmark = null;
                        CatalogScreen.resumeHistoryFromAlternativeSources(
                                a, openingBookmark, s.key, "原片源链接已失效", true);
                        return;
                    }
                    ensureLoadingStateVisible(loadingState, detailsBody, loadingDetached);
                    loadingState.setText("暂未获取到可播放的剧集资源");
                    syncSourceTopPillLabel.run();
                };

        final MobileDetailRoutePicker.DetailRouteSession routeSession =
                new MobileDetailRoutePicker.DetailRouteSession(
                        a,
                        ticket,
                        listing,
                        (pickedSite, pickedVideo, pickedLineIdx, userInitiated) -> {
                            if (a.isFinishing()
                                    || ticket != a.generation
                                    || a.current != screen
                                    || pickedSite == null
                                    || pickedVideo == null) {
                                return;
                            }
                            boolean wasInlinePlaying =
                                    a.inlinePlayer != null && !isInlinePlayerClosed(a.inlinePlayer);
                            if (wasInlinePlaying && CrossSourceHistoryMerger.isEnabled(a)) {
                                WatchHistory.Entry liveSnap =
                                        a.inlinePlayer.snapshotCurrentBookmark();
                                a.inlinePlayer.flushHistoryProgress();
                                if (liveSnap != null) {
                                    a.historyFallbackBookmark = liveSnap;
                                }
                            }
                            activeSiteRef[0] = pickedSite;
                            siteBadge.setText(
                                    MobileDetailRoutePicker.cleanSiteDisplayName(pickedSite.name));
                            syncFavStyle.run();
                            if (pickedLineIdx >= 0
                                    && pickedVideo.lines != null
                                    && pickedLineIdx < pickedVideo.lines.size()) {
                                requestedSwitchLineIdx[0] = pickedLineIdx;
                                requestedSwitchLineRef[0] = pickedVideo.lines.get(pickedLineIdx);
                            } else {
                                requestedSwitchLineIdx[0] = -1;
                                requestedSwitchLineRef[0] = null;
                            }
                            try {
                                present.accept(pickedVideo);
                            } catch (Exception e) {
                                AppLog.w("MobileDetailScreen", "apply switched source failed", e);
                            }
                            syncSourceTopPillLabel.run();
                            if (userInitiated) {
                                PrimaryPlayAction switchedAction = latestResolvedActionRef[0];
                                String cleanSiteName =
                                        MobileDetailRoutePicker.cleanSiteDisplayName(
                                                pickedSite.name);
                                if (wasInlinePlaying
                                        && CrossSourceHistoryMerger.isEnabled(a)
                                        && switchedAction != null
                                        && !switchedAction.requiresReselection
                                        && switchedAction.line != null
                                        && switchedAction.episode != null) {
                                    int carryMs = Math.max(0, switchedAction.resumePositionMs);
                                    a.resumeAt = carryMs;
                                    handleDetailEpisodeTap(
                                            a,
                                            pickedSite,
                                            pickedVideo,
                                            switchedAction.line,
                                            switchedAction.episode,
                                            switchedAction.episodeIndex + 1,
                                            true);
                                    if (carryMs >= 5000) {
                                        a.toast(
                                                "已换源至「"
                                                        + cleanSiteName
                                                        + "」· 从 "
                                                        + PlaybackController.formatTime(carryMs)
                                                        + " 继续");
                                    } else {
                                        a.toast("已换源至「" + cleanSiteName + "」");
                                    }
                                    return;
                                }
                                String lineSuffix =
                                        pickedLineIdx >= 0
                                                        && switchedAction != null
                                                        && switchedAction.line != null
                                                        && switchedAction.line.name != null
                                                        && !switchedAction.line.name.isEmpty()
                                                ? (" · " + switchedAction.line.name)
                                                : (pickedLineIdx >= 0
                                                                && pickedVideo.lines != null
                                                                && pickedLineIdx
                                                                        < pickedVideo.lines.size()
                                                        ? (" · "
                                                                + pickedVideo.lines.get(
                                                                                pickedLineIdx)
                                                                        .name)
                                                        : (" · "
                                                                + (pickedVideo.lines == null
                                                                        ? 0
                                                                        : pickedVideo.lines.size())
                                                                + "条线路"));
                                String resumeSuffix =
                                        switchedAction != null
                                                        && switchedAction.resumePositionMs >= 5000
                                                ? (" · 可从 "
                                                        + PlaybackController.formatTime(
                                                                switchedAction.resumePositionMs)
                                                        + " 继续")
                                                : "";
                                a.toast("已切换至「" + cleanSiteName + "」" + lineSuffix + resumeSuffix);
                            }
                        },
                        new MobileDetailRoutePicker.StatusObserver() {
                            @Override
                            public void onRouteSessionChanged(
                                    MobileDetailRoutePicker.DetailRouteSession session) {
                                if (a.isFinishing()
                                        || ticket != a.generation
                                        || a.current != screen) return;
                                syncSourceTopPillLabel.run();
                                if (!loadingDetached[0]) {
                                    MobileDetailRoutePicker.DepotState st =
                                            session.stateFor(session.activeDepotId());
                                    if (st != null && st.searching && st.totalCount > 0) {
                                        loadingState.setText(
                                                "正在「"
                                                        + st.option.name
                                                        + "」并发搜索《"
                                                        + listing.title
                                                        + "》各线路 ("
                                                        + st.completedCount
                                                        + "/"
                                                        + st.totalCount
                                                        + ")…");
                                    } else if (st != null && st.configLoading) {
                                        loadingState.setText(
                                                "正在加载子仓「" + st.option.name + "」并拉取匹配线路…");
                                    }
                                }
                            }

                            @Override
                            public void onCuratedStreamExhausted(
                                    MobileDetailRoutePicker.DetailRouteSession session) {
                                if (a.isFinishing()
                                        || ticket != a.generation
                                        || a.current != screen
                                        || loadingDetached[0]) return;
                                loadingState.setText("您已添加的订阅源中暂未找到《" + listing.title + "》的播放资源");
                                detailsBody.removeAllViews();
                                LinearLayout ctaRow = a.row();
                                ctaRow.setGravity(Gravity.CENTER);

                                TextView pickerCta = a.text("切换子仓 / 片源", 13.5f, p.accentOnFill);
                                pickerCta.setTag("detail-empty-route-picker");
                                pickerCta.setTypeface(null, Typeface.BOLD);
                                pickerCta.setGravity(Gravity.CENTER);
                                pickerCta.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
                                pickerCta.setBackground(MobileTheme.accentPillBg(a, 999));
                                MobileMotion.bindPress(pickerCta, 0.94f);
                                pickerCta.setOnClickListener(
                                        v -> {
                                            if (openRoutePopoverRef[0] != null) {
                                                openRoutePopoverRef[0].run();
                                            }
                                        });
                                ctaRow.addView(pickerCta, new LinearLayout.LayoutParams(-2, -2));

                                TextView searchCta =
                                        a.text("全源手动搜索", 13.5f, MobileTheme.ceramicControlInk(p));
                                searchCta.setTypeface(null, Typeface.BOLD);
                                searchCta.setGravity(Gravity.CENTER);
                                searchCta.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
                                searchCta.setBackground(MobileTheme.ceramicControlBg(a, 999f));
                                MobileMotion.bindPress(searchCta, 0.94f);
                                searchCta.setOnClickListener(
                                        v -> MobileRootShell.openSearch(a, listing.title));
                                LinearLayout.LayoutParams slp =
                                        new LinearLayout.LayoutParams(-2, -2);
                                slp.leftMargin = a.dp(10);
                                ctaRow.addView(searchCta, slp);

                                LinearLayout.LayoutParams rlp =
                                        new LinearLayout.LayoutParams(-1, -2);
                                detailsBody.addView(ctaRow, rlp);
                            }
                        });
        routeSessionRef[0] = routeSession;
        activeRouteSession = routeSession;
        synchronized (a.pageRequests) {
            a.pageRequests.add(
                    new java.util.concurrent.FutureTask<Void>(() -> {}, null) {
                        @Override
                        public boolean cancel(boolean mayInterruptIfRunning) {
                            routeSession.cancelAll();
                            return super.cancel(mayInterruptIfRunning);
                        }
                    });
        }

        openRoutePopoverRef[0] =
                () -> {
                    if (a.isFinishing() || ticket != a.generation) return;
                    MobileDetailRoutePicker.showPopover(
                            a,
                            routeSession,
                            activeSiteRef[0],
                            activeVideoRef[0],
                            activeDetailLineIndex,
                            null);
                };

        trySameSiteRecoverRef[0] =
                () -> {
                    if (sameSiteHistoryRetried[0]
                            || openingBookmark == null
                            || !s.searchable
                            || openingBookmark.title == null
                            || openingBookmark.title.trim().isEmpty()) {
                        showUnavailableFallback.run();
                        return;
                    }
                    sameSiteHistoryRetried[0] = true;
                    ensureLoadingStateVisible(loadingState, detailsBody, loadingDetached);
                    loadingState.setText("正在从「" + s.name + "」重新匹配剧集与上次进度…");
                    a.details.execute(
                            () -> {
                                Cms.Video recovered = null;
                                try {
                                    String cleanKw =
                                            HistoryResumeMatcher.cleanSearchTitle(
                                                    openingBookmark.title);
                                    SourceEngine eng = SourceController.engine(a, s, recoverCtx);
                                    List<Cms.Video> cands =
                                            Cms.listing(eng.search(cleanKw, 1)).videos;
                                    Cms.Video bestCand = null;
                                    int bestScore = 54;
                                    if (cands != null) {
                                        String recoverSiteName = s != null ? s.name : "";
                                        for (Cms.Video cand : cands) {
                                            if (cand == null) continue;
                                            if (MobileDetailRoutePicker.isLikelyNonFeatureItem(
                                                    openingBookmark.title, cand, recoverSiteName)) {
                                                continue;
                                            }
                                            int sc =
                                                    HistoryResumeMatcher.scoreTitleMatch(
                                                            openingBookmark, cand);
                                            if (openingBookmark.id != null
                                                    && openingBookmark.id.equals(cand.id)) {
                                                sc += 20;
                                            }
                                            if (sc > bestScore) {
                                                bestScore = sc;
                                                bestCand = cand;
                                            }
                                        }
                                    }
                                    if (bestCand != null) {
                                        boolean hasInline = false;
                                        if (bestCand.lines != null) {
                                            for (Cms.Line line : bestCand.lines) {
                                                if (line != null
                                                        && line.episodes != null
                                                        && !line.episodes.isEmpty()) {
                                                    hasInline = true;
                                                    break;
                                                }
                                            }
                                        }
                                        if (hasInline) {
                                            recovered = bestCand;
                                        } else {
                                            Cms.Listing det = Cms.listing(eng.detail(bestCand.id));
                                            if (det != null && !det.videos.isEmpty()) {
                                                recovered = det.videos.get(0);
                                            }
                                        }
                                        if (recovered != null
                                                && !MobileDetailRoutePicker
                                                        .isDetailConsistentWithTarget(
                                                                openingBookmark.title,
                                                                bestCand,
                                                                recovered,
                                                                s != null ? s.name : "")) {
                                            recovered = null;
                                        }
                                        if (recovered != null) {
                                            if (Cms.Site.isGenericPlaceholderVodId(recovered.id)
                                                    && !Cms.Site.isGenericPlaceholderVodId(
                                                            bestCand.id)) {
                                                recovered.id = bestCand.id;
                                            }
                                            recovered.title =
                                                    resolveDetailDisplayTitle(
                                                            openingBookmark.title,
                                                            Cms.resolveBestTitle(
                                                                    recovered.title,
                                                                    bestCand.title),
                                                            false);
                                            if (recovered.poster == null
                                                    || recovered.poster.trim().isEmpty()) {
                                                recovered.poster =
                                                        bestCand.poster != null
                                                                        && !bestCand.poster
                                                                                .trim()
                                                                                .isEmpty()
                                                                ? bestCand.poster
                                                                : openingBookmark.poster;
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) {
                                    recovered = null;
                                }
                                final Cms.Video finalVideo = recovered;
                                boolean hasLines = false;
                                if (finalVideo != null && finalVideo.lines != null) {
                                    for (Cms.Line l : finalVideo.lines) {
                                        if (l != null
                                                && l.episodes != null
                                                && !l.episodes.isEmpty()) {
                                            hasLines = true;
                                            break;
                                        }
                                    }
                                }
                                final boolean readyPlayable = hasLines;
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || a.current != screen
                                                    || ticket != a.generation
                                                    || !recoverCtx.matches(
                                                            a.config,
                                                            a.privateMode,
                                                            a.engineEpoch)) {
                                                return;
                                            }
                                            if (readyPlayable) {
                                                WatchHistory.Entry rebound =
                                                        WatchHistory.cloneEntry(openingBookmark);
                                                if (rebound != null) {
                                                    if (!Cms.Site.isGenericPlaceholderVodId(
                                                            finalVideo.id)) {
                                                        rebound.id = finalVideo.id;
                                                    }
                                                    if (Cms.Site.looksLikeNetdiskShareId(
                                                            finalVideo.id)) {
                                                        rebound.shareUrl = finalVideo.id.trim();
                                                    }
                                                    if (!a.privateMode
                                                            && !Cms.Site.isGenericPlaceholderVodId(
                                                                    rebound.id)
                                                            && !Objects.equals(
                                                                    openingBookmark.key(),
                                                                    rebound.key())) {
                                                        WatchHistory.enqueueUpsert(
                                                                a.historyPersistence(), rebound);
                                                        CloudSyncDialog.removeHistoryWithTombstone(
                                                                a, openingBookmark.key(), null);
                                                    }
                                                    a.historyFallbackBookmark = rebound;
                                                }
                                                try {
                                                    present.accept(finalVideo);
                                                } catch (Exception e) {
                                                    AppLog.w(
                                                            "MobileDetailScreen",
                                                            "present recovered detail failed",
                                                            e);
                                                }
                                            } else {
                                                showUnavailableFallback.run();
                                            }
                                        });
                            });
                };

        if (ready == null && MobileCuratedDiscovery.isCuratedSite(s)) {
            if (openingBookmark != null) {
                loadingState.setText("正在各订阅源并发匹配《" + listing.title + "》的续播片源…");
            }
            bgMultiSourceStarted[0] = true;
            resolveCuratedFromUserSources(
                    a,
                    listing,
                    activeSiteRef,
                    siteBadge,
                    sourceTopBtn,
                    syncFavStyle,
                    playBtnWrap,
                    loadingState,
                    detailsBody,
                    present,
                    null);
        } else if (ready == null) {
            if (openingBookmark != null
                    && s.searchable
                    && Cms.Site.isGenericPlaceholderVodId(listing.id)) {
                trySameSiteRecoverRef[0].run();
            } else if (!hasPlayableLines(listing)
                    && isPlaceholderDetailTargetId(listing.id)
                    && shouldAutoResolveAlternateSourcesForEmptyDetail(s, listing, null)) {
                autoCrossSourceTriggered[0] = true;
                bgMultiSourceStarted[0] = true;
                loadingState.setVisibility(View.VISIBLE);
                loadingState.setText("当前片单无直链详情，正在从其他订阅源匹配《" + listing.title + "》…");
                resolveCuratedFromUserSources(
                        a,
                        listing,
                        activeSiteRef,
                        siteBadge,
                        sourceTopBtn,
                        syncFavStyle,
                        playBtnWrap,
                        loadingState,
                        detailsBody,
                        present,
                        s != null ? s.key : null);
            } else if (hasPlayableLines(listing)) {
                // Fast-path: search/home CMS listings with inline episodes render immediately on
                // frame 1 with zero wait, then silently enrich missing synopsis in the background.
                try {
                    present.accept(listing);
                } catch (Exception e) {
                    AppLog.w("MobileDetailScreen", "present inline listing failed", e);
                }
                if (listing.description == null || listing.description.trim().isEmpty()) {
                    a.loadDetail(
                            s,
                            listing.id,
                            enriched -> {
                                if (userSelectedDetailTarget) return;
                                present.accept(enriched);
                            },
                            null);
                }
            } else {
                // Synchronous memory-cache fast-path: if prefetched or recently visited, render
                // immediately on frame 1 (0ms wait) without hopping through the thread pool.
                Cms.Video memCached = null;
                if (s != null && s.key != null && listing.id != null && !listing.id.isEmpty()) {
                    String cacheKey =
                            a.engineEpoch + ":" + s.key.length() + ":" + s.key + listing.id;
                    String rawCached = a.detailCache.get(cacheKey);
                    if (rawCached != null) {
                        try {
                            List<Cms.Video> parsed = Cms.listing(rawCached).videos;
                            if (!parsed.isEmpty() && hasPlayableLines(parsed.get(0))) {
                                memCached = parsed.get(0);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (memCached != null) {
                    try {
                        present.accept(memCached);
                    } catch (Exception e) {
                        AppLog.w("MobileDetailScreen", "present cached detail failed", e);
                    }
                } else {
                    final boolean[] detailSettled = {false};
                    final java.util.concurrent.Future<?>[] detailReqRef = {null};
                    Runnable detailTimeoutWatchdog =
                            () -> {
                                if (detailSettled[0]
                                        || loadingDetached[0]
                                        || bgMultiSourceStarted[0]
                                        || activeSiteRef[0] != s
                                        || a.isFinishing()
                                        || a.current != screen
                                        || ticket != a.generation) {
                                    return;
                                }
                                detailSettled[0] = true;
                                if (detailReqRef[0] != null && !detailReqRef[0].isDone()) {
                                    detailReqRef[0].cancel(true);
                                }
                                attachLoadingStateInDetailsBody(
                                        loadingState, detailsBody, loadingDetached);
                                loadingState.setText("当前片源加载剧集资源响应超时，请点击重试或切换其他片源");
                                LinearLayout ctaRow = a.row();
                                ctaRow.setGravity(Gravity.CENTER);
                                ctaRow.setPadding(0, a.dp(12), 0, 0);
                                TextView retryBtn = a.text("重新加载", 13.5f, p.accentOnFill);
                                retryBtn.setTypeface(null, Typeface.BOLD);
                                retryBtn.setGravity(Gravity.CENTER);
                                retryBtn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
                                retryBtn.setBackground(MobileTheme.accentPillBg(a, 999));
                                MobileMotion.bindPress(retryBtn, 0.94f);
                                retryBtn.setOnClickListener(
                                        v -> MobileDetailScreen.show(a, s, listing, null));
                                ctaRow.addView(retryBtn, new LinearLayout.LayoutParams(-2, -2));
                                TextView switchBtn =
                                        a.text(
                                                "切换片源 / 线路",
                                                13.5f,
                                                MobileTheme.ceramicControlInk(p));
                                switchBtn.setTypeface(null, Typeface.BOLD);
                                switchBtn.setGravity(Gravity.CENTER);
                                switchBtn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
                                switchBtn.setBackground(MobileTheme.ceramicControlBg(a, 999f));
                                MobileMotion.bindPress(switchBtn, 0.94f);
                                switchBtn.setOnClickListener(
                                        v -> {
                                            if (openRoutePopoverRef[0] != null) {
                                                openRoutePopoverRef[0].run();
                                            }
                                        });
                                LinearLayout.LayoutParams slp =
                                        new LinearLayout.LayoutParams(-2, -2);
                                slp.leftMargin = a.dp(10);
                                ctaRow.addView(switchBtn, slp);
                                detailsBody.addView(ctaRow, new LinearLayout.LayoutParams(-1, -2));
                            };
                    a.ui.postDelayed(detailTimeoutWatchdog, 18_000L);
                    detailReqRef[0] =
                            a.loadDetail(
                                    s,
                                    listing.id,
                                    loaded -> {
                                        if (detailSettled[0] || activeSiteRef[0] != s) return;
                                        detailSettled[0] = true;
                                        a.ui.removeCallbacks(detailTimeoutWatchdog);
                                        present.accept(loaded);
                                    },
                                    err -> {
                                        if (detailSettled[0] || activeSiteRef[0] != s) return;
                                        detailSettled[0] = true;
                                        a.ui.removeCallbacks(detailTimeoutWatchdog);
                                        if (a.isFinishing()
                                                || a.current != screen
                                                || ticket != a.generation
                                                || !recoverCtx.matches(
                                                        a.config, a.privateMode, a.engineEpoch)) {
                                            return;
                                        }
                                        if (openingBookmark != null
                                                && s.searchable
                                                && !sameSiteHistoryRetried[0]) {
                                            trySameSiteRecoverRef[0].run();
                                            return;
                                        }
                                        if (!autoCrossSourceTriggered[0]
                                                && shouldAutoResolveAlternateSourcesForEmptyDetail(
                                                        s, listing, err)) {
                                            autoCrossSourceTriggered[0] = true;
                                            bgMultiSourceStarted[0] = true;
                                            ensureLoadingStateVisible(
                                                    loadingState, detailsBody, loadingDetached);
                                            loadingState.setText(
                                                    "当前片单未返回播放详情，正在从其他订阅源并发匹配《"
                                                            + listing.title
                                                            + "》…");
                                            sourceTopBtn.setText("匹配线路…");
                                            srcDownIcon.setVisibility(View.VISIBLE);
                                            resolveCuratedFromUserSources(
                                                    a,
                                                    listing,
                                                    activeSiteRef,
                                                    siteBadge,
                                                    sourceTopBtn,
                                                    syncFavStyle,
                                                    playBtnWrap,
                                                    loadingState,
                                                    detailsBody,
                                                    present,
                                                    s != null ? s.key : null);
                                            return;
                                        }
                                        ensureLoadingStateVisible(
                                                loadingState, detailsBody, loadingDetached);
                                        loadingState.setText(a.message(err));
                                    });
                }
            }
        } else {
            try {
                present.accept(ready);
            } catch (Exception e) {
                AppLog.w("MobileDetailScreen", "present detail failed", e);
            }
        }
    }

    /**
     * Resolves a curated discovery item strictly from the user's own added subscription sources
     * (matching iOS {@code _resolveCuratedFromUserSources}). Never supplies built-in streams.
     */
    static boolean sameHistoryTitle(String aTitle, String bTitle) {
        if (aTitle == null || bTitle == null) return false;
        String ca = HistoryResumeMatcher.cleanSearchTitle(aTitle);
        String cb = HistoryResumeMatcher.cleanSearchTitle(bTitle);
        return !ca.isEmpty() && ca.equalsIgnoreCase(cb);
    }

    private static void resolveCuratedFromUserSources(
            final MainActivity a,
            final Cms.Video targetVideo,
            final Cms.Site[] activeSiteRef,
            final TextView siteBadge,
            final TextView sourceTopBtn,
            final Runnable syncFavStyle,
            final LinearLayout playBtnWrap,
            final TextView loadingState,
            final LinearLayout detailsBody,
            final MainActivity.Done<Cms.Video> present) {
        resolveCuratedFromUserSources(
                a,
                targetVideo,
                activeSiteRef,
                siteBadge,
                sourceTopBtn,
                syncFavStyle,
                playBtnWrap,
                loadingState,
                detailsBody,
                present,
                null);
    }

    private static void resolveCuratedFromUserSources(
            final MainActivity a,
            final Cms.Video targetVideo,
            final Cms.Site[] activeSiteRef,
            final TextView siteBadge,
            final TextView sourceTopBtn,
            final Runnable syncFavStyle,
            final LinearLayout playBtnWrap,
            final TextView loadingState,
            final LinearLayout detailsBody,
            final MainActivity.Done<Cms.Video> present,
            final String excludeSiteKey) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        MainActivity.pruneExpiredQuarantinedFinishSites();
        // Instant 0ms fast-path: return cached or background-prefetched curated match immediately.
        CuratedSourceRace.Match cachedHit =
                CuratedSourceRace.getCached(a.engineEpoch, targetVideo.title, a.config);
        if (cachedHit != null
                && cachedHit.site != null
                && cachedHit.video != null
                && a.available(cachedHit.site)
                && !MainActivity.QUARANTINED_FINISH_SITES.contains(cachedHit.site.key)
                && (excludeSiteKey == null || !excludeSiteKey.equals(cachedHit.site.key))
                && hasPlayableLines(cachedHit.video)) {
            activeSiteRef[0] = cachedHit.site;
            siteBadge.setText(cachedHit.site.name);
            sourceTopBtn.setText(cachedHit.site.name);
            syncFavStyle.run();
            try {
                present.accept(cachedHit.video);
            } catch (Exception e) {
                AppLog.w("MobileDetailScreen", "present cached curated failed", e);
            }
            return;
        }

        final List<Cms.Site> candidates = collectCuratedSearchCandidates(a, excludeSiteKey);
        if (candidates.isEmpty()
                && (activeRouteSession == null || !activeRouteSession.hasExtraOrPendingDepots())) {
            playBtnWrap.removeAllViews();
            Button noSrcPlay = new Button(a);
            noSrcPlay.setTag("detail-play");
            noSrcPlay.setAllCaps(false);
            noSrcPlay.setSingleLine(true);
            noSrcPlay.setGravity(Gravity.CENTER);
            noSrcPlay.setTextSize(14.5f);
            noSrcPlay.setTypeface(null, Typeface.BOLD);
            noSrcPlay.setTextColor(p.accentOnFill);
            noSrcPlay.setBackground(MobileTheme.primaryActionBg(a));
            noSrcPlay.setText("暂无数据 · 请添加订阅资源");
            MobileMotion.bindPress(noSrcPlay, 0.96f);
            noSrcPlay.setOnClickListener(
                    v -> {
                        a.toast("暂无片源数据，请先添加订阅资源");
                        UiWidgets.showMobileImportDialog(a);
                    });
            int noSrcPlayH = resolveLiveMinTouchPx(a);
            noSrcPlay.setMinimumHeight(noSrcPlayH);
            playBtnWrap.addView(noSrcPlay, new LinearLayout.LayoutParams(-1, noSrcPlayH));
            loadingState.setText("暂无片源数据，请先添加订阅资源后再播放《" + targetVideo.title + "》");
            return;
        }

        // Stream concurrently across ALL searchable sources (including non-changeable & >16 sites),
        // presenting the first fetched playable source immediately while discovering alternatives
        // in the background and cascading to additional sub-depots if the active depot has 0 hits.
        if (activeRouteSession != null && activeRouteSession.isAlive()) {
            activeRouteSession.startStreamingDepot(
                    activeRouteSession.activeDepotId(), true, true, excludeSiteKey);
            return;
        }

        final int ticket = a.generation;
        final List<String> queries = CuratedSourceRace.buildExpandedQueries(targetVideo.title);
        final TvSearchContext context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        java.util.concurrent.Future<?> raceFuture =
                RequestScope.submit(
                        a.raceCoord,
                        () -> {
                            a.beginBackgroundRace();
                            CuratedSourceRace.Match match;
                            try {
                                match =
                                        CuratedSourceRace.find(
                                                candidates,
                                                a.details,
                                                candidate ->
                                                        matchPlayable(
                                                                a,
                                                                context,
                                                                candidate,
                                                                queries,
                                                                targetVideo),
                                                14_000);
                            } finally {
                                a.endBackgroundRace();
                            }
                            if (match != null) {
                                CuratedSourceRace.putCached(
                                        context.engineEpoch, targetVideo.title, match);
                            }
                            final Cms.Site finalSite = match == null ? null : match.site;
                            final Cms.Video finalVideo = match == null ? null : match.video;
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing()
                                                || ticket != a.generation
                                                || !context.matches(
                                                        a.config, a.privateMode, a.engineEpoch))
                                            return;
                                        if (finalSite != null && finalVideo != null) {
                                            activeSiteRef[0] = finalSite;
                                            siteBadge.setText(finalSite.name);
                                            sourceTopBtn.setText(finalSite.name);
                                            syncFavStyle.run();
                                            try {
                                                present.accept(finalVideo);
                                            } catch (Exception e) {
                                                AppLog.w(
                                                        "MobileDetailScreen",
                                                        "present curated failed",
                                                        e);
                                            }
                                            return;
                                        }
                                        loadingState.setText(
                                                "您已添加的订阅源中暂未找到《" + targetVideo.title + "》的播放资源");
                                        TextView searchCta =
                                                a.text("全源手动搜索", 13.5f, p.accentOnFill);
                                        searchCta.setTypeface(null, Typeface.BOLD);
                                        searchCta.setGravity(Gravity.CENTER);
                                        searchCta.setPadding(
                                                a.dp(20), a.dp(10), a.dp(20), a.dp(10));
                                        searchCta.setBackground(MobileTheme.accentPillBg(a, 999));
                                        MobileMotion.bindPress(searchCta, 0.94f);
                                        searchCta.setOnClickListener(
                                                v ->
                                                        MobileRootShell.openSearch(
                                                                a, targetVideo.title));
                                        LinearLayout.LayoutParams lp =
                                                new LinearLayout.LayoutParams(-2, -2);
                                        lp.gravity = Gravity.CENTER_HORIZONTAL;
                                        detailsBody.addView(searchCta, lp);
                                    });
                        });
        synchronized (a.pageRequests) {
            a.pageRequests.add(raceFuture);
        }
    }

    private static final java.util.concurrent.ExecutorService CURATED_PREFETCH_EXEC =
            java.util.concurrent.Executors.newFixedThreadPool(
                    2,
                    r -> {
                        Thread t = new Thread(r, "curated-prefetch");
                        t.setDaemon(true);
                        t.setPriority(Thread.MIN_PRIORITY);
                        return t;
                    });

    private static List<Cms.Site> collectCuratedSearchCandidates(MainActivity a) {
        return collectCuratedSearchCandidates(a, null);
    }

    private static List<Cms.Site> collectCuratedSearchCandidates(
            MainActivity a, String excludeSiteKey) {
        if (a == null || a.config == null || a.config.sites == null) {
            return java.util.Collections.emptyList();
        }
        return MobileDetailRoutePicker.collectAvailableCandidatesFromConfig(
                a, a.config, excludeSiteKey);
    }

    /**
     * Silently pre-resolves the top visible curated gallery cards in the background so tapping a
     * superhero/curated card hits the in-memory match cache in 0ms.
     */
    static void prefetchCuratedItems(
            final MainActivity a, final List<Cms.Video> items, int maxItems) {
        if (a == null
                || a.privateMode
                || a.isFinishing()
                || items == null
                || items.isEmpty()
                || a.config == null) {
            return;
        }
        final List<Cms.Site> rawCandidates = collectCuratedSearchCandidates(a);
        if (rawCandidates.isEmpty()) return;
        boolean quarkReady = false;
        try {
            quarkReady = AccountPanel.isDriveLoggedIn(a, NetdiskStore.DRIVE_QUARK);
        } catch (Throwable ignored) {
        }
        final List<Cms.Site> candidates = new ArrayList<>(rawCandidates.size());
        for (Cms.Site cand : rawCandidates) {
            if (!quarkReady && MobileDetailRoutePicker.isLikelyNetdiskSource(cand)) continue;
            candidates.add(cand);
        }
        if (candidates.isEmpty()) return;
        final List<Cms.Site> topSites = candidates.subList(0, Math.min(8, candidates.size()));
        final TvSearchContext context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        final int count = Math.min(Math.max(1, maxItems), items.size());
        final List<Cms.Video> toWarm = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Cms.Video v = items.get(i);
            if (v == null || v.title == null || v.title.trim().isEmpty()) continue;
            if (CuratedSourceRace.getCached(context.engineEpoch, v.title, a.config) != null) {
                continue;
            }
            toWarm.add(v);
        }
        if (toWarm.isEmpty()) return;
        for (final Cms.Video item : toWarm) {
            final List<String> queries = CuratedSourceRace.buildSearchQueries(item.title);
            CURATED_PREFETCH_EXEC.execute(
                    () -> {
                        if (a.isFinishing() || !context.matchesSession(a.config, a.privateMode)) {
                            return;
                        }
                        if (CuratedSourceRace.getCached(context.engineEpoch, item.title, a.config)
                                != null) {
                            return;
                        }
                        a.beginBackgroundRace();
                        try {
                            CuratedSourceRace.Match hit =
                                    CuratedSourceRace.find(
                                            topSites,
                                            a.details,
                                            cand -> matchPlayable(a, context, cand, queries, item),
                                            4500);
                            if (hit != null && context.matchesSession(a.config, a.privateMode)) {
                                CuratedSourceRace.putCached(context.engineEpoch, item.title, hit);
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            a.endBackgroundRace();
                        }
                    });
        }
    }

    static boolean isPlaceholderEpisodeUrl(String rawUrl) {
        if (rawUrl == null) return true;
        String t = rawUrl.trim().toLowerCase(Locale.ROOT);
        return t.isEmpty()
                || "no_data".equals(t)
                || "nodata".equals(t)
                || "none".equals(t)
                || "null".equals(t)
                || "undefined".equals(t)
                || "#".equals(t);
    }

    static boolean isPlaceholderDetailTargetId(String id) {
        if (id == null) return true;
        String t = id.trim().toLowerCase(Locale.ROOT);
        return t.isEmpty()
                || "no_data".equals(t)
                || "nodata".equals(t)
                || "none".equals(t)
                || "null".equals(t)
                || "undefined".equals(t)
                || "empty".equals(t)
                || "#".equals(t)
                || "msearch".equals(t)
                || "msearch:".equals(t)
                || "search:".equals(t);
    }

    /**
     * Pure-JVM classifier identifying catalog / playlist ("片单" / 豆瓣 / 榜单 / 推荐) sites that list
     * titles on Home without serving playable video streams in {@code detailContent}.
     */
    static boolean isPlaylistOrCatalogSite(Cms.Site site) {
        if (site == null) return false;
        if (MobileCuratedDiscovery.isCuratedSite(site)) return true;
        if (SourceController.isConfigOrNetdiskSite(site)
                || ConfigCenterBridge.isConfigCenterSite(site)
                || site.isNetdiskSite()
                || PersonalNetdiskLibrary.isPersonalCloudSiteKey(site.key)) {
            return false;
        }
        String api = site.api == null ? "" : site.api.trim().toLowerCase(Locale.ROOT);
        if (api.startsWith(MobileEmbyLibrary.PREFIX) || api.startsWith(AlistEngine.PREFIX)) {
            return false;
        }
        String key = site.key == null ? "" : site.key.trim().toLowerCase(Locale.ROOT);
        String name = site.name == null ? "" : site.name.trim().toLowerCase(Locale.ROOT);
        String merged = api + " " + key + " " + name;
        if (merged.contains("csp_douban")
                || merged.contains("csp_doudou")
                || merged.contains("csp_home")
                || merged.contains("csp_tmdb")
                || merged.contains("csp_bangumi")
                || merged.contains("douban")
                || merged.contains("豆瓣")
                || merged.contains("片单")
                || merged.contains("影单")
                || merged.contains("热播榜")
                || merged.contains("排行榜")
                || merged.contains("影视榜")
                || merged.contains("榜单")
                || merged.contains("新片榜")
                || merged.contains("推荐榜")
                || merged.contains("豆豆")
                || merged.contains("选片")) {
            return true;
        }
        return !site.searchable
                && (merged.contains("推荐")
                        || merged.contains("首页")
                        || merged.contains("tmdb")
                        || merged.contains("imdb")
                        || merged.contains("hot")
                        || merged.contains("top"));
    }

    static boolean isEmptyDetailFallbackError(Throwable err, Cms.Site site) {
        if (err == null) return false;
        Throwable cur = err;
        for (int depth = 0; cur != null && depth < 6; depth++) {
            if (cur instanceof InterruptedException) return false;
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (msg.contains("来源没有返回影片详情")
                        || msg.contains("没有返回影片详情")
                        || msg.contains("没有影片返回")
                        || msg.contains("来源没有返回 JSON list")
                        || msg.contains("JS 来源未返回数据")
                        || msg.contains("来源没有返回 JSON")
                        || msg.contains("暂无影片详情")
                        || lower.contains("empty detail")
                        || lower.contains("no_data")) {
                    return true;
                }
            }
            if (cur.getCause() == cur) break;
            cur = cur.getCause();
        }
        return isPlaylistOrCatalogSite(site);
    }

    /**
     * Pure-JVM decision determining whether an empty/missing detail response (e.g. tapping a title
     * on a 片单 / 豆瓣 / 榜单 site whose {@code detailContent} returns {@code {"list":[]}} or
     * metadata without playable streams) should automatically resolve playable routes across the
     * user's other subscriptions instead of dead-ending with "来源没有返回影片详情".
     */
    static boolean shouldAutoResolveAlternateSourcesForEmptyDetail(
            Cms.Site site, Cms.Video listing, Throwable err) {
        if (site == null || listing == null) return false;
        if (listing.title == null || listing.title.trim().isEmpty()) return false;
        if (SourceController.isConfigOrNetdiskSite(site)
                || ConfigCenterBridge.isConfigCenterSite(site)
                || site.isNetdiskSite()
                || PersonalNetdiskLibrary.isPersonalCloudSiteKey(site.key)) {
            return false;
        }
        String key = site.key == null ? "" : site.key.trim();
        if ("live".equals(key) || MobileDownloads.DOWNLOAD_SITE_KEY.equals(key)) return false;
        if ("qa_fixture".equals(key)
                && listing.poster != null
                && listing.poster.startsWith("fixture://")) {
            return false;
        }
        String api = site.api == null ? "" : site.api.trim().toLowerCase(Locale.ROOT);
        if (api.startsWith(MobileEmbyLibrary.PREFIX) || api.startsWith(AlistEngine.PREFIX)) {
            return false;
        }
        return isPlaylistOrCatalogSite(site)
                || isPlaceholderDetailTargetId(listing.id)
                || isEmptyDetailFallbackError(err, site);
    }

    static boolean hasPlayableLines(Cms.Video video) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return false;
        for (Cms.Line line : video.lines) {
            if (line == null || line.episodes == null || line.episodes.isEmpty()) continue;
            for (Cms.Episode ep : line.episodes) {
                if (ep != null && !isPlaceholderEpisodeUrl(ep.url)) {
                    return true;
                }
            }
        }
        return false;
    }

    static CuratedSourceRace.Match probeSiteForDetail(
            MainActivity a,
            TvSearchContext context,
            Cms.Site site,
            List<String> queries,
            Cms.Video targetVideo)
            throws Exception {
        return matchPlayable(a, context, site, queries, targetVideo);
    }

    private static CuratedSourceRace.Match matchPlayable(
            MainActivity a,
            TvSearchContext context,
            Cms.Site site,
            List<String> queries,
            Cms.Video targetVideo)
            throws Exception {
        long t0 = android.os.SystemClock.elapsedRealtime();
        boolean okOutcome = false;
        String prevExtSite = MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
        if (site != null && site.key != null) {
            MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(site.key);
        }
        try {
            SourceEngine engine = SourceController.engine(a, site, context);
            Cms.Video best = null;
            int score = 0;
            String siteName = site == null ? "" : (site.name == null ? "" : site.name);
            for (int qi = 0; qi < queries.size(); qi++) {
                String q = queries.get(qi);
                if (q == null || q.isEmpty()) continue;
                RequestScope.checkCurrent();
                List<Cms.Video> found = Cms.listing(engine.search(q, 1, site.quickSearch)).videos;
                if ((found == null || found.isEmpty()) && site.quickSearch && qi == 0) {
                    RequestScope.checkCurrent();
                    found = Cms.listing(engine.search(q, 1, false)).videos;
                }
                okOutcome = true;
                if (found != null) {
                    for (Cms.Video item : found) {
                        int value =
                                MobileDetailRoutePicker.computeDetailMatchScore(
                                        targetVideo.title, item, siteName);
                        if (value >= 60 && value > score) {
                            best = item;
                            score = value;
                        }
                    }
                }
                if (best != null && score >= CuratedSourceRace.SCORE_HIGH) break;
                if (best != null && qi == 0 && queries.size() > 1) {
                    break;
                }
            }
            if (best == null) return null;
            RequestScope.checkCurrent();
            Cms.Video detailed;
            if (hasPlayableLines(best)) {
                detailed = best;
            } else {
                String id = best.id;
                String key = context.engineEpoch + ":" + site.key.length() + ":" + site.key + id;
                String raw = a.detailCache.get(key);
                if (raw == null) raw = a.detailFlights.get(key, () -> engine.detail(id));
                List<Cms.Video> result = Cms.listing(raw).videos;
                if (result.isEmpty()) return null;
                detailed = result.get(0);
                RequestScope.checkCurrent();
                if (!context.matchesSession(a.config, a.privateMode)) return null;
                if (hasPlayableLines(detailed)) {
                    a.detailCache.put(key, raw);
                }
            }
            for (java.util.Iterator<Cms.Line> it = detailed.lines.iterator(); it.hasNext(); )
                if (it.next().episodes.isEmpty()) it.remove();
            if (detailed.lines.isEmpty()) return null;
            RequestScope.checkCurrent();
            if (!context.matchesSession(a.config, a.privateMode)) return null;
            if (!MobileDetailRoutePicker.isDetailConsistentWithTarget(
                    targetVideo.title, best, detailed, siteName)) {
                return null;
            }
            detailed.title =
                    resolveDetailDisplayTitle(
                            targetVideo.title,
                            Cms.resolveBestTitle(detailed.title, best.title),
                            true);
            if (detailed.poster == null || detailed.poster.trim().isEmpty()) {
                detailed.poster = targetVideo.poster;
            }
            if (isPlaceholderMeta(detailed.year) && !isPlaceholderMeta(targetVideo.year)) {
                detailed.year = targetVideo.year;
            }
            if (isPlaceholderMeta(detailed.area) && !isPlaceholderMeta(targetVideo.area)) {
                detailed.area = targetVideo.area;
            }
            if (isPlaceholderMeta(detailed.genre) && !isPlaceholderMeta(targetVideo.genre)) {
                detailed.genre = targetVideo.genre;
            }
            if (isPlaceholderMeta(detailed.tag) && !isPlaceholderMeta(targetVideo.tag)) {
                detailed.tag = targetVideo.tag;
            }
            if (detailed.actor == null || detailed.actor.trim().isEmpty()) {
                detailed.actor = targetVideo.actor;
            }
            if ((detailed.description == null
                            || detailed.description.trim().isEmpty()
                            || looksLikeLivestreamMetaText(detailed.description))
                    && targetVideo.description != null
                    && !targetVideo.description.trim().isEmpty()) {
                detailed.description = targetVideo.description;
            }
            if (detailed.remarks == null || detailed.remarks.trim().isEmpty()) {
                detailed.remarks = targetVideo.remarks;
            }
            return new CuratedSourceRace.Match(site, detailed, score);
        } finally {
            if (prevExtSite == null) {
                MainActivity.ACTIVE_EXTENSION_SITE_KEY.remove();
            } else {
                MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(prevExtSite);
            }
            long elapsed = android.os.SystemClock.elapsedRealtime() - t0;
            CuratedSourceRace.recordOutcome(site != null ? site.key : "", okOutcome, elapsed);
        }
    }

    private static final Pattern RESOURCE_FILE_EXT_PATTERN =
            Pattern.compile(
                    "(?i)\\.(?:mp4|mkv|avi|mov|ts|m3u8|flv|rmvb|wmv|iso|webm|mpg|mpeg|m4v)\\b");
    private static final Pattern RESOURCE_CODEC_NOISE_PATTERN =
            Pattern.compile(
                    "(?i)(?:\\b(?:2160p|1080p|720p|480p|web-dl|webrip|bluray|blu-ray|bdrip|remux|hdr10\\+?|dovi|hevc|h\\.?265|h\\.?264|x265|x264|ddp5\\.1|atmos|10bit|60fps|s\\d{1,2}e\\d{1,3})\\b"
                            + "|[\\u4e00-\\u9fa5A-Za-z0-9]+\\.[A-Za-z0-9]+\\.(?:19\\d{2}|20\\d{2}|2160p|1080p|web|blu|h265|h264)"
                            + "|全\\d+集|更新至\\d+集|第?\\d+-\\d+集|高码率|无水印|内封简繁|国粤双语|中英双字|bd中字|hd中字|tc抢先|蓝光原盘)");

    static boolean looksLikeLivestreamMetaText(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String s = text.trim();
        return s.contains("状态：直播中")
                || s.contains("状态:直播中")
                || (s.contains("分区：") && s.contains("热度："))
                || (s.contains("分区:") && s.contains("热度:"));
    }

    private static final Pattern GENERIC_JUNK_TITLE_PATTERN =
            Pattern.compile(
                    "(?i)^(?:视频|资源|文件|合集|正片|影片|剧集|未知视频|未命名|video|movie|clip|file|episode|ep)[\\s_\\-]*\\d*$|^\\d{1,2}$");

    static boolean isGenericJunkTitle(String title) {
        if (title == null) return false;
        String t = title.trim();
        return !t.isEmpty() && GENERIC_JUNK_TITLE_PATTERN.matcher(t).matches();
    }

    /**
     * Pure-JVM detector for raw media filenames, release-group tags, episode-range spam, or
     * promo-wrapped commentary titles returned by third-party spider {@code vod_name} fields.
     */
    static boolean looksLikeResourceFilenameOrNoisyTitle(
            String candidateTitle, String cleanReference) {
        if (candidateTitle == null) return false;
        String c = candidateTitle.trim();
        if (c.isEmpty()) return false;
        if (isGenericJunkTitle(c)) return true;
        if (RESOURCE_FILE_EXT_PATTERN.matcher(c).find()) return true;
        if (RESOURCE_CODEC_NOISE_PATTERN.matcher(c).find()) return true;
        if (looksLikeLivestreamMetaText(c)) return true;
        String ref = cleanReference == null ? "" : cleanReference.trim();
        if (!ref.isEmpty() && !Cms.isPlaceholderTitle(ref) && !isGenericJunkTitle(ref)) {
            if ((c.contains("《" + ref + "》") || c.contains("【" + ref + "】"))
                    && c.length() > ref.length() + 4) {
                return true;
            }
            String coreC = MobileDetailRoutePicker.extractCoreTitleKey(c);
            String coreRef = MobileDetailRoutePicker.extractCoreTitleKey(ref);
            if (coreRef.length() >= 2
                    && coreC.contains(coreRef)
                    && c.length() >= ref.length() * 2
                    && c.length() > ref.length() + 6) {
                return true;
            }
        }
        return false;
    }

    /**
     * Pure-JVM detail title resolver that keeps authoritative curated/listing titles intact and
     * prevents raw resource filenames, codec tags, or unrelated spider {@code vod_name} values from
     * corrupting the displayed drama title on {@link MobileDetailScreen}.
     */
    static String resolveDetailDisplayTitle(
            String listingTitle, String detailTitle, boolean authoritativeListing) {
        String cleanListing = listingTitle == null ? "" : listingTitle.trim();
        String cleanDetail = detailTitle == null ? "" : detailTitle.trim();
        boolean listingBlank =
                Cms.isPlaceholderTitle(cleanListing) || isGenericJunkTitle(cleanListing);
        boolean detailBlank =
                Cms.isPlaceholderTitle(cleanDetail) || isGenericJunkTitle(cleanDetail);
        if (listingBlank) {
            return detailBlank ? Cms.resolveBestTitle(cleanDetail, cleanListing) : cleanDetail;
        }
        if (detailBlank) {
            return cleanListing;
        }
        String lk = MobileDetailRoutePicker.extractCoreTitleKey(cleanListing);
        String dk = MobileDetailRoutePicker.extractCoreTitleKey(cleanDetail);
        boolean related =
                !lk.isEmpty()
                        && !dk.isEmpty()
                        && (lk.equals(dk) || dk.contains(lk) || lk.contains(dk));
        if (!related) {
            // Completely unrelated detail title (e.g., broken spider returning a song/file name):
            // NEVER let a shorter unrelated title overwrite a clean long listing title.
            return cleanListing;
        }
        boolean detailNoisy = looksLikeResourceFilenameOrNoisyTitle(cleanDetail, cleanListing);
        boolean listingNoisy = looksLikeResourceFilenameOrNoisyTitle(cleanListing, cleanDetail);
        if (authoritativeListing) {
            if (listingNoisy && !detailNoisy) {
                return cleanDetail;
            }
            return cleanListing;
        }
        if (detailNoisy && !listingNoisy) {
            return cleanListing;
        }
        if (listingNoisy && !detailNoisy) {
            return cleanDetail;
        }
        return Cms.resolveBestTitle(cleanDetail, cleanListing);
    }

    private static final Pattern SYNOPSIS_BR_PATTERN = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern SYNOPSIS_BLOCK_END_PATTERN =
            Pattern.compile("(?i)</(?:p|div|li)\\s*>");
    private static final Pattern SYNOPSIS_TAG_PATTERN = Pattern.compile("<[^>]*>");
    private static final Pattern SYNOPSIS_SPACE_PATTERN = Pattern.compile("[ \\t\\x0B\\f]+");
    private static final Pattern SYNOPSIS_CR_PATTERN = Pattern.compile("\\r\\n|\\r");
    private static final Pattern SYNOPSIS_TRIM_LINE_PATTERN = Pattern.compile(" *\\n *");
    private static final Pattern SYNOPSIS_MULTI_NL_PATTERN = Pattern.compile("\\n{3,}");

    static String sanitizeSynopsisText(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\u00A0', ' ').replace('\u200B', ' ');
        s = SYNOPSIS_BR_PATTERN.matcher(s).replaceAll("\n");
        s = SYNOPSIS_BLOCK_END_PATTERN.matcher(s).replaceAll("\n");
        s = SYNOPSIS_TAG_PATTERN.matcher(s).replaceAll("");
        s =
                s.replace("&nbsp;", " ")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&#39;", "'");
        s = SYNOPSIS_SPACE_PATTERN.matcher(s).replaceAll(" ");
        s = SYNOPSIS_CR_PATTERN.matcher(s).replaceAll("\n");
        s = SYNOPSIS_TRIM_LINE_PATTERN.matcher(s).replaceAll("\n");
        return SYNOPSIS_MULTI_NL_PATTERN.matcher(s).replaceAll("\n\n").trim();
    }

    static final class DetailMetadata {
        final String year;
        final String country;
        final String category;
        final List<String> genres;
        final String remarks;

        DetailMetadata(
                String year, String country, String category, List<String> genres, String remarks) {
            this.year = year == null ? "" : year.trim();
            this.country = country == null ? "" : country.trim();
            this.category = category == null ? "" : category.trim();
            this.genres =
                    genres == null || genres.isEmpty()
                            ? Collections.<String>emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(genres));
            this.remarks = remarks == null ? "" : remarks.trim();
        }

        String genresLine() {
            if (genres.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < genres.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(genres.get(i));
            }
            return sb.toString();
        }
    }

    static boolean isPlaceholderMeta(String raw) {
        if (raw == null) return true;
        String s = raw.trim();
        if (s.isEmpty()) return true;
        return "未知".equals(s)
                || "暂无".equals(s)
                || "内详".equals(s)
                || "其他".equals(s)
                || "其它".equals(s)
                || "null".equalsIgnoreCase(s)
                || "none".equalsIgnoreCase(s)
                || "n/a".equalsIgnoreCase(s)
                || "-".equals(s)
                || "--".equals(s);
    }

    private static String normalizeCountryToken(String raw) {
        if (isPlaceholderMeta(raw)) return "";
        String s = raw.trim();
        if ("大陆".equals(s) || "内地".equals(s) || "国产".equals(s) || "中国内地".equals(s)) {
            return "中国大陆";
        }
        if ("香港".equals(s) || "港".equals(s)) return "中国香港";
        if ("台湾".equals(s) || "台".equals(s)) return "中国台湾";
        if ("澳门".equals(s)) return "中国澳门";
        if (s.matches("[A-Za-z]{2}")) {
            return TmdbService.localizeCountryCode(s);
        }
        return s;
    }

    private static String cleanCountryString(String raw) {
        if (isPlaceholderMeta(raw)) return "";
        String[] parts = raw.split("[,/，、;；\\s]+");
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            String tok = normalizeCountryToken(part);
            if (tok.isEmpty() || !seen.add(tok)) continue;
            if (sb.length() > 0) sb.append(" / ");
            sb.append(tok);
            if (seen.size() >= 2) break;
        }
        return sb.toString();
    }

    private static String inferCategoryLabel(
            Cms.Video v,
            String doubanCategory,
            boolean hasTmdbMeta,
            boolean tmdbIsTv,
            List<String> genres,
            int epCount) {
        if (v != null && v.id != null && !v.id.isEmpty()) {
            String curatedCat = MobileCuratedDiscovery.categoryLabelFor(v);
            if (!isPlaceholderMeta(curatedCat)) return curatedCat;
        }
        String joinedGenre =
                (genres == null ? "" : genres.toString())
                        + " "
                        + (v == null || v.tag == null ? "" : v.tag)
                        + " "
                        + (v == null || v.genre == null ? "" : v.genre);
        if (joinedGenre.contains("动漫")
                || joinedGenre.contains("动画")
                || joinedGenre.contains("番剧")) {
            return "动漫";
        }
        if (joinedGenre.contains("纪录片") || joinedGenre.contains("纪录")) return "纪录片";
        if (joinedGenre.contains("综艺")
                || joinedGenre.contains("真人秀")
                || joinedGenre.contains("脱口秀")) {
            return "综艺";
        }
        if (joinedGenre.contains("短剧")) return "短剧";
        if (!isPlaceholderMeta(doubanCategory)) return doubanCategory.trim();
        if (v != null && v.tag != null) {
            String tag = v.tag.trim();
            if (tag.contains("电影") || tag.endsWith("片")) return "电影";
            if (tag.contains("剧")) return "电视剧";
        }
        if (hasTmdbMeta) {
            return tmdbIsTv ? "电视剧" : "电影";
        }
        if (epCount > 1) return "电视剧";
        if (epCount == 1) return "电影";
        return "";
    }

    /**
     * Pure-JVM metadata resolver unifying CMS, Curated, TMDB (localized ISO country codes), and
     * Douban Rexxar fields so detail pages always show Year, real Country/Region (never false
     * "未知"), Category (类别), and Genres (类型).
     */
    static DetailMetadata resolveDetailMetadata(
            Cms.Video v,
            String tmdbYear,
            String tmdbOriginCountries,
            String tmdbGenres,
            boolean hasTmdbMeta,
            boolean tmdbIsTv,
            String doubanYear,
            String doubanCountries,
            String doubanGenres,
            String doubanCategory,
            int epCount) {
        String year = "";
        for (String cand : new String[] {tmdbYear, doubanYear, v == null ? "" : v.year}) {
            if (isPlaceholderMeta(cand)) continue;
            Matcher m = Pattern.compile("((?:19|20)\\d{2})").matcher(cand);
            if (m.find()) {
                year = m.group(1);
                break;
            }
        }

        // Prefer authoritative TMDB localized countries or Douban countries whenever CMS area is
        // missing/placeholder ("未知"/"其他"); if CMS has a real country and TMDB/Douban hasn't
        // resolved yet, use the normalized CMS country immediately.
        String tmdbCountry = TmdbService.localizeOriginCountryCsv(tmdbOriginCountries, 2);
        String doubanCountry = cleanCountryString(doubanCountries);
        String cmsCountry = v == null ? "" : cleanCountryString(v.area);
        String country;
        if (!tmdbCountry.isEmpty()) {
            country = tmdbCountry;
        } else if (!doubanCountry.isEmpty()) {
            country = doubanCountry;
        } else {
            country = cmsCountry;
        }

        // Collect deduplicated genres (类型) from TMDB -> Douban -> CMS genre -> non-category tag
        java.util.Set<String> genreSet = new java.util.LinkedHashSet<>();
        String[] genreSources =
                new String[] {
                    tmdbGenres,
                    doubanGenres,
                    v == null ? "" : v.genre,
                    v == null ? "" : MobileCuratedDiscovery.genreFor(v),
                    v == null ? "" : v.tag
                };
        for (String src : genreSources) {
            if (isPlaceholderMeta(src)) continue;
            String[] tokens = src.split("[,/，、·;；|\\s]+");
            for (String rawTok : tokens) {
                String tok = rawTok == null ? "" : rawTok.trim();
                if (isPlaceholderMeta(tok)) continue;
                if (tok.equals("电影")
                        || tok.equals("电视剧")
                        || tok.equals("连续剧")
                        || tok.equals("剧集")
                        || tok.equals("国产剧")
                        || tok.equals("欧美剧")
                        || tok.equals("日韩剧")
                        || tok.equals("美剧")
                        || tok.equals("韩剧")
                        || tok.equals("日剧")
                        || tok.equals("港剧")
                        || tok.equals("台剧")
                        || tok.equals("港台剧")) {
                    continue;
                }
                if (country.contains(tok) || tok.equals(year)) continue;
                if (genreSet.add(tok) && genreSet.size() >= 3) break;
            }
            if (genreSet.size() >= 3) break;
        }
        List<String> genres = new ArrayList<>(genreSet);

        String category =
                inferCategoryLabel(v, doubanCategory, hasTmdbMeta, tmdbIsTv, genres, epCount);

        String remarks = "";
        if (v != null && !isPlaceholderMeta(v.remarks)) {
            String rem = v.remarks.trim();
            // Avoid duplicating a raw "豆瓣 8.5" remark pill when ratings bar already renders it
            if (!rem.startsWith("豆瓣 ")) {
                remarks = rem;
            }
        }
        if (remarks.isEmpty() && epCount > 1) {
            remarks = "共" + epCount + "集";
        }
        return new DetailMetadata(year, country, category, genres, remarks);
    }

    private static DetailMetadata resolveCurrentDetailMetadata(Cms.Video v, int epCount) {
        return resolveDetailMetadata(
                v,
                activeTmdbYear,
                activeTmdbOriginCountries,
                activeTmdbGenres,
                activeTmdbId > 0,
                activeTmdbIsTv,
                activeDoubanYear,
                activeDoubanCountries,
                activeDoubanGenres,
                activeDoubanCategory,
                epCount);
    }

    private static String buildSynopsisMetaSubtitle(Cms.Video v) {
        if (v == null) return "剧情简介";
        DetailMetadata meta = resolveCurrentDetailMetadata(v, 0);
        List<String> parts = new ArrayList<>();
        if (!meta.year.isEmpty()) parts.add(meta.year);
        if (!meta.country.isEmpty()) parts.add(meta.country);
        if (!meta.category.isEmpty()) parts.add(meta.category);
        if (!meta.genres.isEmpty()) parts.add(meta.genresLine());
        return parts.isEmpty() ? "剧情简介与演职员" : TextUtils.join(" · ", parts);
    }

    private static void showSynopsisBottomSheet(
            MainActivity a, String title, String subtitle, String rawBody) {
        if (a == null || a.isFinishing()) return;
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout body = a.vertical();
        body.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(10));
        String cleaned = sanitizeSynopsisText(rawBody);
        TextView msg = a.text(cleaned.isEmpty() ? "暂无剧情简介" : cleaned, 14.5f, p.textPrimary);
        msg.setHorizontallyScrolling(false);
        msg.setMaxLines(Integer.MAX_VALUE);
        msg.setEllipsize(null);
        msg.setLineSpacing(a.dp(4.5f), 1.06f);
        msg.setTextIsSelectable(true);
        body.addView(msg, new LinearLayout.LayoutParams(-1, -2));
        MobileBottomSheet.showHandle(
                a,
                Cms.isPlaceholderTitle(title) ? "影片简介" : title,
                subtitle,
                null,
                null,
                body,
                true);
    }

    private static void showEpisodeSynopsisSheet(
            MainActivity a, String title, String subtitle, String rawBody, Runnable onPlay) {
        if (a == null || a.isFinishing()) return;
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout body = a.vertical();
        body.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(10));
        String cleaned = sanitizeSynopsisText(rawBody);
        TextView msg = a.text(cleaned.isEmpty() ? "暂无本集简介" : cleaned, 14.5f, p.textPrimary);
        msg.setHorizontallyScrolling(false);
        msg.setMaxLines(Integer.MAX_VALUE);
        msg.setEllipsize(null);
        msg.setLineSpacing(a.dp(4.5f), 1.06f);
        msg.setTextIsSelectable(true);
        body.addView(msg, new LinearLayout.LayoutParams(-1, -2));

        final Dialog[] dlgRef = {null};
        if (onPlay != null) {
            a.gap(body, 16);
            TextView playCta = a.text("▶  立即播放本集", 14.5f, p.accentOnFill);
            playCta.setTypeface(null, Typeface.BOLD);
            playCta.setGravity(Gravity.CENTER);
            playCta.setBackground(MobileTheme.accentPillBg(a, 14));
            playCta.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(12));
            MobileMotion.bindPress(playCta, 0.97f);
            playCta.setOnClickListener(
                    v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        onPlay.run();
                    });
            body.addView(playCta, new LinearLayout.LayoutParams(-1, a.dp(46)));
        }
        dlgRef[0] =
                MobileBottomSheet.show(
                        a,
                        Cms.isPlaceholderTitle(title) ? "分集简介" : title,
                        subtitle,
                        null,
                        null,
                        body,
                        true);
    }

    private static void applyHeroPillsTheme(
            MainActivity a, LinearLayout pillsRow, boolean overDarkBackdrop) {
        if (a == null || pillsRow == null) return;
        MobileTheme.Palette p = MobileTheme.of(a);
        for (int i = 0; i < pillsRow.getChildCount(); i++) {
            View child = pillsRow.getChildAt(i);
            if (child instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) child;
                for (int j = 0; j < row.getChildCount(); j++) {
                    View pillV = row.getChildAt(j);
                    if (pillV instanceof TextView) {
                        TextView tv = (TextView) pillV;
                        if (overDarkBackdrop) {
                            tv.setTextColor(0xF5FFFFFF);
                            tv.setBackground(a.bg(0x40000000, 999));
                        } else {
                            tv.setTextColor(p.textSecondary);
                            tv.setBackground(MobileTheme.subtleBg(a, 999));
                        }
                    }
                }
            } else if (child instanceof TextView && "detail-hero-genres".equals(child.getTag())) {
                TextView genreTv = (TextView) child;
                if (overDarkBackdrop) {
                    genreTv.setTextColor(0xDBFFFFFF);
                    genreTv.setShadowLayer(a.dp(6), 0, a.dp(1), 0xA0000000);
                } else {
                    genreTv.setTextColor(p.textSecondary);
                    genreTv.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
                }
            }
        }
    }

    private static void populateHeroPills(
            MainActivity a, LinearLayout pillsRow, Cms.Video v, int epCount) {
        pillsRow.removeAllViews();
        pillsRow.setOrientation(LinearLayout.VERTICAL);
        DetailMetadata meta = resolveCurrentDetailMetadata(v, epCount);
        DetailPostureHost liveHost = sActiveHost.get();
        boolean overDarkBackdrop = liveHost == null || liveHost.lastHeroDarkBackdrop;
        MobileTheme.Palette p = MobileTheme.of(a);

        // Row 1: Primary editorial pills — Year · Country/Region · Category (类别) · Remarks
        List<String> primaryTags = new ArrayList<>();
        if (!meta.year.isEmpty()) primaryTags.add(meta.year);
        if (!meta.country.isEmpty()) primaryTags.add(meta.country);
        if (!meta.category.isEmpty()) primaryTags.add(meta.category);
        if (!meta.remarks.isEmpty() && primaryTags.size() < 4) {
            primaryTags.add(meta.remarks);
        }

        if (!primaryTags.isEmpty()) {
            LinearLayout row1 = a.row();
            row1.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < primaryTags.size(); i++) {
                TextView pill =
                        a.text(
                                primaryTags.get(i),
                                12f,
                                overDarkBackdrop ? 0xF5FFFFFF : p.textSecondary);
                pill.setTypeface(null, Typeface.BOLD);
                pill.setSingleLine(true);
                pill.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
                pill.setBackground(
                        overDarkBackdrop ? a.bg(0x40000000, 999) : MobileTheme.subtleBg(a, 999));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) lp.leftMargin = a.dp(6);
                row1.addView(pill, lp);
            }
            pillsRow.addView(row1, new LinearLayout.LayoutParams(-2, -2));
        }

        // Row 2: Clean Genres line (类型) right below so Year, Country/Region, Category, and Genre
        // are all clearly visible without clipping or clutter
        String genreLine = meta.genresLine();
        if (!genreLine.isEmpty()) {
            TextView genreTv =
                    a.text(genreLine, 12.5f, overDarkBackdrop ? 0xDBFFFFFF : p.textSecondary);
            genreTv.setTag("detail-hero-genres");
            genreTv.setSingleLine(true);
            genreTv.setEllipsize(TextUtils.TruncateAt.END);
            if (overDarkBackdrop) {
                genreTv.setShadowLayer(a.dp(6), 0, a.dp(1), 0xA0000000);
            } else {
                genreTv.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
            }
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
            glp.topMargin = primaryTags.isEmpty() ? 0 : a.dp(6);
            pillsRow.addView(genreTv, glp);
        }
    }

    private static void restoreScrollAfterLayout(MainActivity a, int savedScrollY) {
        if (a == null || a.scroll == null || savedScrollY <= 0) return;
        final View scroll = a.scroll;
        scroll.post(() -> scroll.scrollTo(0, savedScrollY));
    }

    static int resolveInitialPageForLineSwitch(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line candLine,
            WatchHistory.Entry remembered,
            boolean descending) {
        if (candLine == null || candLine.episodes == null || candLine.episodes.isEmpty()) {
            return 0;
        }
        if (remembered == null) return 0;
        int total = candLine.episodes.size();
        boolean fromCrossSource = site != null && !Objects.equals(remembered.site, site.key);
        int matchedIdx = -1;
        if (!fromCrossSource && HistoryResumeMatcher.isSameBookmarkLine(candLine, remembered)) {
            int idx = HistoryResumeMatcher.findMatchedEpisodeIndex(candLine, remembered);
            if (idx >= 0
                    && idx < total
                    && HistoryResumeMatcher.matchesBookmarkSelection(
                            candLine, candLine.episodes.get(idx), idx, remembered)) {
                matchedIdx = idx;
            }
        } else if (fromCrossSource || CrossSourceHistoryMerger.isEnabled(a)) {
            HistoryResumeMatcher.EpisodeMatch m =
                    HistoryResumeMatcher.matchEpisodeOnSpecificLine(
                            video, candLine, remembered, true);
            if (m != null && m.episode != null) {
                matchedIdx = candLine.episodes.indexOf(m.episode);
            }
        }
        if (matchedIdx < 0 || matchedIdx >= total) return 0;
        int visIdx = descending ? (total - 1 - matchedIdx) : matchedIdx;
        return Math.max(0, visIdx / 50);
    }

    static void renderMobileEpisodes(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            int lineIndex,
            int page,
            LinearLayout panel,
            WatchHistory.Entry remembered,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return;
        final int safeLineIdx = Math.max(0, Math.min(lineIndex, video.lines.size() - 1));
        final Cms.Line line = video.lines.get(safeLineIdx);
        final int total = line.episodes.size();
        final int safePage = EpisodeSelection.boundPage(page, total);
        activeDetailLineIndex = safeLineIdx;
        activeDetailPage = safePage;

        final int savedScrollY = a.scroll != null ? a.scroll.getScrollY() : 0;
        if (a.current != null) {
            a.current.selection.select(line.name, safePage, total);
        }

        // Preserve horizontal line strip scroll & update active line pills in place when available
        HorizontalScrollView existingLineScroll = null;
        LinearLayout existingLineRow = null;
        int savedLineScrollX = 0;
        View existingLinesTag = panel.findViewWithTag("detail-line-scroll");
        if (existingLinesTag instanceof HorizontalScrollView && !video.lines.isEmpty()) {
            existingLineScroll = (HorizontalScrollView) existingLinesTag;
            savedLineScrollX = existingLineScroll.getScrollX();
            if (existingLineScroll.getChildCount() > 0
                    && existingLineScroll.getChildAt(0) instanceof LinearLayout) {
                existingLineRow = (LinearLayout) existingLineScroll.getChildAt(0);
            }
        }

        final MobileTheme.Palette p = MobileTheme.of(a);
        final boolean descending = activeVideoDescending;
        final SeasonMeta curSeason = parseSeasonMeta(video.title);
        final boolean multiEpisode = shouldShowMultiEpisodeTools(total);
        // Snapshot AI gate state & clean mode ONCE per episode-list render (P1-7: avoid O(N)
        // Ed25519
        // signature verifications across 50/200 episodes on the UI thread).
        final boolean renderAiUnlocked = !a.isTvDevice() && AiBetaGate.isUnlocked(a);
        final boolean renderScrapeDisabled = MobileSeriesScrape.isScrapeDisabled(a, site, video);
        final int renderStoredCleanMode =
                !a.isTvDevice()
                        ? (renderScrapeDisabled
                                ? 1
                                : a.mobilePrefs().getInt(Prefs.EPISODE_CLEAN_MODE, 0))
                        : 0;
        final boolean rememberedFromCrossSource =
                remembered != null && site != null && !Objects.equals(remembered.site, site.key);
        final boolean lineMatchesBookmark =
                remembered != null
                        && !rememberedFromCrossSource
                        && HistoryResumeMatcher.isSameBookmarkLine(line, remembered);
        final boolean hasExplicitEpisodeOnLine =
                selectedEpisodeIndex >= 0
                        && selectedEpisodeIndex < total
                        && matchesSelectedEpisodeLine(safeLineIdx, line);
        final boolean crossLineCarryOnSameSite =
                !rememberedFromCrossSource
                        && remembered != null
                        && userSelectedDetailTarget
                        && userExplicitlySwitchedLine
                        && !hasExplicitEpisodeOnLine
                        && !lineMatchesBookmark
                        && CrossSourceHistoryMerger.isEnabled(a);
        final PrimaryPlayAction renderPlayAction =
                (rememberedFromCrossSource || crossLineCarryOnSameSite)
                        ? resolveCrossSourcePlayAction(
                                a,
                                site,
                                video,
                                safeLineIdx,
                                remembered,
                                userSelectedDetailTarget,
                                line,
                                hasExplicitEpisodeOnLine ? selectedEpisodeIndex : -1,
                                awaitingExplicitReselection,
                                renderAiUnlocked,
                                renderStoredCleanMode)
                        : resolvePrimaryPlayAction(
                                video,
                                safeLineIdx,
                                remembered,
                                userSelectedDetailTarget,
                                line,
                                hasExplicitEpisodeOnLine
                                        ? selectedEpisodeIndex
                                        : (lineMatchesBookmark
                                                ? HistoryResumeMatcher.findMatchedEpisodeIndex(
                                                        line, remembered)
                                                : 0),
                                awaitingExplicitReselection,
                                renderAiUnlocked,
                                renderStoredCleanMode);

        int activeEpIdx = renderPlayAction.requiresReselection ? -1 : 0;
        if (hasExplicitEpisodeOnLine) {
            activeEpIdx = selectedEpisodeIndex;
        } else if (!renderPlayAction.requiresReselection && renderPlayAction.line == line) {
            activeEpIdx = Math.max(0, Math.min(renderPlayAction.episodeIndex, total - 1));
        } else if (lineMatchesBookmark && !renderPlayAction.requiresReselection) {
            activeEpIdx = HistoryResumeMatcher.findMatchedEpisodeIndex(line, remembered);
        }
        final int renderedActiveEpIdx = activeEpIdx;

        // Update HarmonyOS Unified Route Deck, Primary Play Button & Hero Download Button
        if (a.root != null) {
            View ratingSiteBadge = a.root.findViewWithTag("detail-rating-site-badge");
            if (ratingSiteBadge != null) {
                ratingSiteBadge.setVisibility(View.GONE);
            }
            View playBtnView = a.root.findViewWithTag("detail-play");
            if (playBtnView instanceof Button && !line.episodes.isEmpty()) {
                bindPrimaryPlayButton(
                        a,
                        site,
                        video,
                        (Button) playBtnView,
                        renderPlayAction,
                        rememberedFromCrossSource);
            }
            View topSourceLabelView = a.root.findViewWithTag("detail-source-picker");
            View topSourceChevron = a.root.findViewWithTag("detail-source-chevron");
            View topSourceClickTarget = a.root.findViewWithTag("detail-source-pill");
            if (topSourceClickTarget == null) topSourceClickTarget = topSourceLabelView;
            int discoveredSrcCount =
                    activeRouteSession == null
                            ? 0
                            : activeRouteSession.totalMatchedSourcesAllDepots();
            if (topSourceLabelView instanceof TextView) {
                String lbl =
                        (line.name == null || line.name.trim().isEmpty())
                                ? "默认线路"
                                : line.name.trim();
                ((TextView) topSourceLabelView).setText(lbl);
            }
            View deckLineCap = a.root.findViewWithTag("detail-route-line-caption");
            if (deckLineCap instanceof TextView) {
                ((TextView) deckLineCap)
                        .setText(
                                video.lines.size() > 1
                                        ? ("线路 (" + video.lines.size() + ")")
                                        : "线路");
            }
            View deckSrcCap = a.root.findViewWithTag("detail-route-source-caption");
            if (deckSrcCap instanceof TextView) {
                ((TextView) deckSrcCap)
                        .setText(
                                discoveredSrcCount > 1
                                        ? ("片源 (" + discoveredSrcCount + ")")
                                        : "片源");
            }
            View deckSrcLbl = a.root.findViewWithTag("detail-inline-switch-lbl");
            if (deckSrcLbl instanceof TextView && site != null) {
                ((TextView) deckSrcLbl)
                        .setText(
                                MobileCuratedDiscovery.isCuratedSite(site)
                                        ? "选择片源"
                                        : MobileDetailRoutePicker.cleanSiteDisplayName(site.name));
            }
            if (topSourceChevron != null) {
                topSourceChevron.setVisibility(View.VISIBLE);
            }
            if (topSourceClickTarget != null) {
                topSourceClickTarget.setOnClickListener(
                        v ->
                                showCurrentSourceLineSheet(
                                        a,
                                        site,
                                        video,
                                        safeLineIdx,
                                        panel,
                                        remembered,
                                        discoveredSeasons,
                                        discoveredLabels));
            }
            final boolean preselectDownload = !renderPlayAction.requiresReselection;
            Cms.Episode pickEp = null;
            int pickIdx = -1;
            if (preselectDownload) {
                if (hasExplicitEpisodeOnLine) {
                    pickIdx = selectedEpisodeIndex;
                    pickEp = line.episodes.get(selectedEpisodeIndex);
                } else if (renderPlayAction.line == line
                        && renderPlayAction.episode != null
                        && renderPlayAction.episodeIndex >= 0
                        && renderPlayAction.episodeIndex < line.episodes.size()) {
                    pickIdx = renderPlayAction.episodeIndex;
                    pickEp = renderPlayAction.episode;
                } else if (lineMatchesBookmark) {
                    int matchedIdx = HistoryResumeMatcher.findMatchedEpisodeIndex(line, remembered);
                    if (matchedIdx >= 0 && matchedIdx < line.episodes.size()) {
                        pickIdx = matchedIdx;
                        pickEp = line.episodes.get(matchedIdx);
                    }
                }
            }
            bindTopDownloadButton(a, site, video, line, pickEp, pickIdx, preselectDownload);
        }

        // Keep line strip in place when switching between lines so its scroll position stays steady
        LinearLayout bodyHost = null;
        if (existingLineScroll != null && existingLineRow != null) {
            View existingBody = panel.findViewWithTag("detail-episodes-body");
            if (existingBody instanceof LinearLayout) {
                bodyHost = (LinearLayout) existingBody;
                bodyHost.removeAllViews();
                for (int i = 0;
                        i < video.lines.size() && i < existingLineRow.getChildCount();
                        i++) {
                    View child = existingLineRow.getChildAt(i);
                    if (child instanceof TextView) {
                        TextView lPill = (TextView) child;
                        boolean activeLine = (i == safeLineIdx);
                        lPill.setTextColor(activeLine ? p.accent : p.textSecondary);
                        lPill.setTypeface(null, activeLine ? Typeface.BOLD : Typeface.NORMAL);
                        lPill.setBackground(
                                MobileTheme.insetControl(
                                        a, MobileTheme.ohosDetailChipBg(a, activeLine, 12f), 0, 7));
                        lPill.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
                    }
                }
                final HorizontalScrollView preservedLineScroll = existingLineScroll;
                final int preservedX = savedLineScrollX;
                View selected = existingLineRow.getChildAt(safeLineIdx);
                preservedLineScroll.post(
                        () -> {
                            int x = preservedX;
                            if (selected != null) {
                                int visibleWidth = preservedLineScroll.getWidth();
                                x = Math.max(x, selected.getRight() - visibleWidth);
                                x = Math.min(x, selected.getLeft());
                            }
                            preservedLineScroll.scrollTo(Math.max(0, x), 0);
                        });
            }
        }

        if (bodyHost == null) {
            panel.removeAllViews();
            disableClippingCompat(panel);

            // 0. HarmonyOS Unified Route Deck (_ohosRouteDeck):
            //    [片源名称 · Full Resource Title · Copy]
            //    [仓库 ▾] | [片源 (N) ▾] | [线路 (M) ▾]  — strictly 0dp/weight=1 single-line cells,
            //    eliminating duplicate換源 buttons and guaranteeing ZERO text overflow!
            if (!video.lines.isEmpty()) {
                LinearLayout routeDeck = a.vertical();
                routeDeck.setTag("ohos-detail-routes");
                routeDeck.setBackground(MobileTheme.ohosDetailCardBg(a, 20f));

                String fullResTitle =
                        (video.title != null && !video.title.trim().isEmpty())
                                ? video.title.trim()
                                : (site != null
                                        ? MobileDetailRoutePicker.cleanSiteDisplayName(site.name)
                                        : "");
                if (!fullResTitle.isEmpty()) {
                    LinearLayout titleStrip = a.row();
                    titleStrip.setTag("ohos-detail-source-title");
                    titleStrip.setGravity(Gravity.CENTER_VERTICAL);
                    titleStrip.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(9));

                    final TextView titleCapTv = a.text("片源名称", 11f, p.textTertiary);
                    titleCapTv.setTypeface(null, Typeface.BOLD);
                    titleCapTv.setSingleLine(true);
                    titleStrip.addView(titleCapTv, new LinearLayout.LayoutParams(-2, -2));

                    TextView titleValTv = a.text(fullResTitle, 12.8f, p.textPrimary);
                    titleValTv.setTypeface(null, Typeface.BOLD);
                    titleValTv.setSingleLine(true);
                    titleValTv.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(0, -2, 1f);
                    tvLp.leftMargin = a.dp(10);
                    tvLp.rightMargin = a.dp(8);
                    titleStrip.addView(titleValTv, tvLp);

                    final TextView copyBadge = a.text("复制", 11f, p.textSecondary);
                    copyBadge.setTypeface(null, Typeface.BOLD);
                    copyBadge.setSingleLine(true);
                    titleStrip.addView(copyBadge, new LinearLayout.LayoutParams(-2, -2));

                    final String toCopy = fullResTitle;
                    Runnable doCopyTitle =
                            () -> {
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager)
                                                a.getSystemService(
                                                        android.content.Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(
                                            android.content.ClipData.newPlainText(
                                                    "MarcoMovie Source Title", toCopy));
                                    titleCapTv.setText("已复制");
                                    titleCapTv.setTextColor(p.success);
                                    copyBadge.setText("✓");
                                    copyBadge.setTextColor(p.success);
                                    a.ui.postDelayed(
                                            () -> {
                                                titleCapTv.setText("片源名称");
                                                titleCapTv.setTextColor(p.textTertiary);
                                                copyBadge.setText("复制");
                                                copyBadge.setTextColor(p.textSecondary);
                                            },
                                            1400L);
                                }
                            };
                    titleStrip.setOnClickListener(v -> doCopyTitle.run());
                    titleStrip.setOnLongClickListener(
                            v -> {
                                doCopyTitle.run();
                                return true;
                            });
                    routeDeck.addView(titleStrip, new LinearLayout.LayoutParams(-1, -2));

                    View hDiv = new View(a);
                    hDiv.setBackgroundColor(p.hairline);
                    LinearLayout.LayoutParams hdLp =
                            new LinearLayout.LayoutParams(-1, MobileTheme.hairlinePx(a));
                    hdLp.leftMargin = a.dp(14);
                    hdLp.rightMargin = a.dp(14);
                    routeDeck.addView(hDiv, hdLp);
                }

                LinearLayout selectorRow = a.row();
                selectorRow.setGravity(Gravity.CENTER_VERTICAL);

                Runnable openRoutePopover =
                        () ->
                                showLinePickerSheet(
                                        a,
                                        site,
                                        video,
                                        safeLineIdx,
                                        panel,
                                        remembered,
                                        discoveredSeasons,
                                        discoveredLabels);
                Runnable openDirectLineSheet =
                        () ->
                                showCurrentSourceLineSheet(
                                        a,
                                        site,
                                        video,
                                        safeLineIdx,
                                        panel,
                                        remembered,
                                        discoveredSeasons,
                                        discoveredLabels);

                int depotCount =
                        (activeRouteSession != null && activeRouteSession.depots != null)
                                ? activeRouteSession.depots.size()
                                : 0;
                if (depotCount > 1) {
                    MobileDetailRoutePicker.DepotState curDs =
                            activeRouteSession.stateFor(activeRouteSession.activeDepotId());
                    String curDepotName =
                            (curDs != null && curDs.option != null) ? curDs.option.name : "当前仓库";
                    selectorRow.addView(
                            buildOhosRouteSelectorCell(
                                    a,
                                    p,
                                    "detail-depot-pill",
                                    null,
                                    null,
                                    null,
                                    "仓库 (" + depotCount + ")",
                                    curDepotName,
                                    openRoutePopover),
                            new LinearLayout.LayoutParams(0, -2, 1f));
                    View vDiv1 = new View(a);
                    vDiv1.setBackgroundColor(p.hairline);
                    selectorRow.addView(
                            vDiv1,
                            new LinearLayout.LayoutParams(MobileTheme.hairlinePx(a), a.dp(26)));
                }

                int matchedCount =
                        activeRouteSession == null
                                ? 0
                                : activeRouteSession.totalMatchedSourcesAllDepots();
                String srcCaption = matchedCount > 1 ? ("片源 (" + matchedCount + ")") : "片源";
                String srcValue =
                        (site != null && !MobileCuratedDiscovery.isCuratedSite(site))
                                ? MobileDetailRoutePicker.cleanSiteDisplayName(site.name)
                                : "切换片源";
                LinearLayout srcCell =
                        buildOhosRouteSelectorCell(
                                a,
                                p,
                                "detail-inline-switch-route",
                                "detail-route-source-caption",
                                "detail-inline-switch-lbl",
                                null,
                                srcCaption,
                                srcValue,
                                openRoutePopover);
                View srcLblV = srcCell.findViewWithTag("detail-inline-switch-lbl");
                if (srcLblV != null) {
                    srcLblV.setContentDescription(
                            matchedCount > 1 ? ("切换片源，共" + matchedCount + "个源") : "切换片源");
                }
                selectorRow.addView(srcCell, new LinearLayout.LayoutParams(0, -2, 1f));

                View vDiv2 = new View(a);
                vDiv2.setBackgroundColor(p.hairline);
                selectorRow.addView(
                        vDiv2, new LinearLayout.LayoutParams(MobileTheme.hairlinePx(a), a.dp(26)));

                String lineCaption =
                        video.lines.size() > 1 ? ("线路 (" + video.lines.size() + ")") : "线路";
                String lineValue =
                        (line.name == null || line.name.trim().isEmpty())
                                ? "默认线路"
                                : line.name.trim();
                selectorRow.addView(
                        buildOhosRouteSelectorCell(
                                a,
                                p,
                                "detail-source-pill",
                                "detail-route-line-caption",
                                "detail-source-picker",
                                "detail-source-chevron",
                                lineCaption,
                                lineValue,
                                openDirectLineSheet),
                        new LinearLayout.LayoutParams(0, -2, 1f));

                routeDeck.addView(selectorRow, new LinearLayout.LayoutParams(-1, -2));
                panel.addView(routeDeck, new LinearLayout.LayoutParams(-1, -2));

                // Sleek quick-line chip strip below the unified Route Deck when >= 2 lines exist
                if (video.lines.size() > 1) {
                    HorizontalScrollView lineScroll = new HorizontalScrollView(a);
                    lineScroll.setTag("detail-line-scroll");
                    lineScroll.setHorizontalScrollBarEnabled(false);
                    disableClippingCompat(lineScroll);
                    lineScroll.setClipToPadding(true);
                    lineScroll.setClipChildren(true);
                    LinearLayout lineRow = a.row();
                    disableClippingCompat(lineRow);
                    lineRow.setGravity(Gravity.CENTER_VERTICAL);
                    for (int i = 0; i < video.lines.size(); i++) {
                        final int targetLineIdx = i;
                        Cms.Line candLine = video.lines.get(i);
                        boolean activeLine = (i == safeLineIdx);
                        TextView lPill =
                                a.text(
                                        candLine.name + " · " + candLine.episodes.size(),
                                        12.2f,
                                        activeLine ? p.accent : p.textSecondary);
                        lPill.setTag("detail-line-pill:" + candLine.lineId());
                        lPill.setTypeface(null, activeLine ? Typeface.BOLD : Typeface.NORMAL);
                        lPill.setGravity(Gravity.CENTER);
                        lPill.setSingleLine(true);
                        lPill.setEllipsize(TextUtils.TruncateAt.END);
                        lPill.setMaxWidth(a.dp(188));
                        lPill.setMinimumHeight(a.dp(46));
                        lPill.setBackground(
                                MobileTheme.insetControl(
                                        a, MobileTheme.ohosDetailChipBg(a, activeLine, 12f), 0, 6));
                        lPill.setPadding(a.dp(12), a.dp(7), a.dp(12), a.dp(7));
                        MobileMotion.bindTactilePress(lPill, 0.96f);
                        lPill.setOnClickListener(
                                v -> {
                                    awaitingExplicitReselection = false;
                                    userSelectedDetailTarget = true;
                                    userExplicitlySwitchedLine = true;
                                    selectedEpisodeLine =
                                            candLine.name == null ? "" : candLine.name;
                                    selectedEpisodeLineId = candLine.lineId();
                                    selectedEpisodeLineIndex = targetLineIdx;
                                    selectedEpisodeIndex = -1;
                                    a.prefs
                                            .edit()
                                            .putString(Prefs.PREFERRED_LINE, candLine.rawName())
                                            .apply();
                                    int initSwitchPage =
                                            resolveInitialPageForLineSwitch(
                                                    a,
                                                    site,
                                                    video,
                                                    candLine,
                                                    remembered,
                                                    activeVideoDescending);
                                    renderMobileEpisodes(
                                            a,
                                            site,
                                            video,
                                            targetLineIdx,
                                            initSwitchPage,
                                            panel,
                                            remembered,
                                            discoveredSeasons,
                                            discoveredLabels);
                                });
                        lPill.setOnLongClickListener(
                                v -> {
                                    openLineManagementSheet(
                                            a,
                                            site,
                                            video,
                                            candLine,
                                            safeLineIdx,
                                            panel,
                                            remembered,
                                            discoveredSeasons,
                                            discoveredLabels);
                                    return true;
                                });
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                        lp.rightMargin = a.dp(6);
                        lineRow.addView(lPill, lp);
                    }
                    lineScroll.addView(lineRow);
                    LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(-1, -2);
                    lsLp.topMargin = a.dp(8);
                    panel.addView(lineScroll, lsLp);
                    View chosenLine = lineRow.getChildAt(safeLineIdx);
                    if (chosenLine != null) {
                        lineScroll.post(
                                () ->
                                        lineScroll.scrollTo(
                                                Math.max(
                                                        0,
                                                        chosenLine.getLeft()
                                                                - (lineScroll.getWidth()
                                                                                - chosenLine
                                                                                        .getWidth())
                                                                        / 2),
                                                0));
                    }
                }
            }

            bodyHost = a.vertical();
            bodyHost.setTag("detail-episodes-body");
            disableClippingCompat(bodyHost);
            LinearLayout.LayoutParams bhLp = new LinearLayout.LayoutParams(-1, -2);
            bhLp.topMargin = a.dp(12);
            panel.addView(bodyHost, bhLp);
        }

        Cms.Episode accountEp =
                a.activeLine == line && line.episodes.contains(a.activeEpisode)
                        ? a.activeEpisode
                        : hasExplicitEpisodeOnLine
                                ? line.episodes.get(selectedEpisodeIndex)
                                : line.episodes.isEmpty() ? null : line.episodes.get(0);
        if (accountEp != null && BiliPlayback.matches(site, line, accountEp)) {
            TextView account = a.text("哔哩哔哩账号", 13, p.accent);
            account.setTag("detail-bili-account");
            account.setGravity(Gravity.CENTER_VERTICAL);
            account.setPadding(a.dp(4), 0, a.dp(12), 0);
            bodyHost.addView(account, new LinearLayout.LayoutParams(-2, a.dp(44)));
            int accountPage = a.generation;
            Runnable play =
                    () -> {
                        if (a.generation != accountPage
                                || a.isFinishing()
                                || !account.isAttachedToWindow()) return;
                        a.biliGuestGeneration = accountPage;
                        a.biliGuestLine = new java.lang.ref.WeakReference<>(line);
                        handleDetailEpisodeTap(
                                a,
                                site,
                                video,
                                line,
                                accountEp,
                                line.episodes.indexOf(accountEp) + 1,
                                true);
                    };
            account.setOnClickListener(
                    view -> BiliPlayback.offer(a, site, accountEp, false, play, play, () -> {}));
        }

        // 1. Header Row: Season Selector + Cleaner + (multi-episode only: Sort & All-Episodes)
        LinearLayout headerRow = a.row();
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        // Use an independently scrollable toolbar when large system type needs more room.
        LinearLayout episodeHeader = a.row();
        HorizontalScrollView toolsScroll = new HorizontalScrollView(a);
        toolsScroll.setHorizontalScrollBarEnabled(false);
        toolsScroll.addView(headerRow, new FrameLayout.LayoutParams(-2, -2));
        bodyHost.addView(episodeHeader, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout seasonBtn = a.row();
        seasonBtn.setTag("detail-season-picker");
        seasonBtn.setGravity(Gravity.CENTER_VERTICAL);
        MobileMotion.bindPress(seasonBtn, 0.96f);

        String headerTitle =
                multiEpisode || discoveredSeasons.size() > 1 ? curSeason.seasonLabel : "正片资源";
        TextView seasonTitle = a.text(headerTitle, 16, p.textPrimary);
        seasonTitle.setTypeface(null, Typeface.BOLD);
        seasonBtn.addView(seasonTitle);

        if (discoveredSeasons.size() > 1) {
            TextView countBadge =
                    a.text("共" + discoveredSeasons.size() + "季", 10.5f, p.textSecondary);
            countBadge.setTypeface(null, Typeface.BOLD);
            countBadge.setPadding(a.dp(7), a.dp(2), a.dp(7), a.dp(2));
            countBadge.setBackground(MobileTheme.subtleBg(a, 999));
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-2, -2);
            cbLp.leftMargin = a.dp(6);
            seasonBtn.addView(countBadge, cbLp);

            MobileIcons.IconView seasonChev =
                    MobileIcons.create(a, MobileIcons.IC_CHEVRON_DOWN, 14f, p.textSecondary);
            LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
            scLp.leftMargin = a.dp(4);
            seasonBtn.addView(seasonChev, scLp);

            seasonBtn.setOnClickListener(
                    v ->
                            showSeasonPickerDialog(
                                    a,
                                    site,
                                    video,
                                    curSeason,
                                    discoveredSeasons,
                                    discoveredLabels));
        }
        seasonTitle.setSingleLine(true);
        seasonTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        seasonTitle.setMaxWidth(a.dp(116));
        episodeHeader.addView(seasonBtn, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams toolbarLp = new LinearLayout.LayoutParams(0, -2, 1f);
        toolbarLp.leftMargin = a.dp(6);
        toolsScroll.setFillViewport(true);
        headerRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        episodeHeader.addView(toolsScroll, toolbarLp);

        LinearLayout inlineDownload = a.row();
        inlineDownload.setTag("inline-episode-download");
        inlineDownload.setContentDescription("下载剧集");
        inlineDownload.setGravity(Gravity.CENTER_VERTICAL);
        inlineDownload.setMinimumHeight(a.dp(48));
        inlineDownload.setPadding(a.dp(11), 0, a.dp(11), 0);
        inlineDownload.setMinimumWidth(a.dp(48));
        inlineDownload.setBackground(
                MobileTheme.insetControl(a, MobileTheme.ohosDetailChipBg(a, false, 999f), 2, 8));
        MobileIcons.IconView inlineDlIcon =
                MobileIcons.create(a, MobileIcons.IC_DOWNLOAD, 12.5f, p.textPrimary);
        LinearLayout.LayoutParams idlIcLp = new LinearLayout.LayoutParams(a.dp(12.5f), a.dp(12.5f));
        idlIcLp.rightMargin = a.dp(4);
        inlineDownload.addView(inlineDlIcon, idlIcLp);
        TextView inlineDlTv = a.text("下载", 12, p.textPrimary);
        inlineDlTv.setTypeface(null, Typeface.BOLD);
        inlineDownload.addView(inlineDlTv);
        MobileMotion.bindPress(inlineDownload, 0.96f);
        View inlineSlot = a.root != null ? a.root.findViewWithTag("detail-inline-slot") : null;
        DetailPostureHost curHostForDl = sActiveHost.get();
        boolean showRightColDownload =
                (inlineSlot != null && inlineSlot.getVisibility() == View.VISIBLE)
                        || (curHostForDl != null
                                && DetailPostureHost.isTabletLandscapeTwoPane(
                                        curHostForDl.activeSpec));
        inlineDownload.setVisibility(showRightColDownload ? View.VISIBLE : View.GONE);
        inlineDownload.setOnClickListener(
                v -> {
                    View download =
                            a.root != null ? a.root.findViewWithTag("episodes-download") : null;
                    if (download != null) download.performClick();
                });
        LinearLayout.LayoutParams idlLp = new LinearLayout.LayoutParams(-2, -2);
        headerRow.addView(inlineDownload, idlLp);

        // Episode Name Purifier Pill (Local Regex / AI when unlocked / Raw)
        final boolean aiUnlocked = renderAiUnlocked;
        final int storedCleanMode = renderStoredCleanMode;
        final int curCleanMode = effectiveEpisodeCleanMode(storedCleanMode, aiUnlocked);
        boolean cleanActive = curCleanMode != 1;
        String cleanLabel = episodeCleanPillLabel(storedCleanMode, aiUnlocked);
        LinearLayout cleanBtn = a.row();
        cleanBtn.setTag("episodes-cleaner");
        cleanBtn.setGravity(Gravity.CENTER_VERTICAL);
        cleanBtn.setMinimumHeight(a.dp(48));
        cleanBtn.setPadding(a.dp(11), 0, a.dp(11), 0);
        cleanBtn.setMinimumWidth(a.dp(48));
        cleanBtn.setBackground(
                MobileTheme.insetControl(
                        a, MobileTheme.ohosDetailChipBg(a, cleanActive, 999f), 2, 8));
        MobileIcons.IconView cleanIcon =
                MobileIcons.create(
                        a, MobileIcons.IC_SPARKLE, 12f, cleanActive ? p.accent : p.textSecondary);
        cleanIcon.setFilled(cleanActive);
        LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(a.dp(12), a.dp(12));
        ciLp.rightMargin = a.dp(4);
        cleanBtn.addView(cleanIcon, ciLp);
        TextView cleanTv = a.text(cleanLabel, 12, cleanActive ? p.accent : p.textPrimary);
        cleanTv.setTypeface(null, Typeface.BOLD);
        cleanBtn.addView(cleanTv);
        MobileMotion.bindPress(cleanBtn, 0.96f);
        cleanBtn.setOnClickListener(
                v -> {
                    boolean nowUnlocked = AiBetaGate.isUnlocked(a);
                    int nextMode =
                            nextEpisodeCleanMode(
                                    storedCleanMode,
                                    nowUnlocked,
                                    AiAssistantService.isConfigured(a));
                    a.mobilePrefs().edit().putInt(Prefs.EPISODE_CLEAN_MODE, nextMode).apply();
                    if (nextMode == 2 && nowUnlocked) {
                        a.toast("正在调用 AI 智能净化集名…");
                        final int cleanTicket = a.generation;
                        AiAssistantService.cleanEpisodesAsync(
                                a,
                                video.title,
                                line.episodes,
                                map -> {
                                    if (a.isFinishing()
                                            || a.isDestroyed()
                                            || cleanTicket != a.generation) {
                                        return;
                                    }
                                    activeAiEpisodeTitles.putAll(map);
                                    int liveLineIdx =
                                            resolveCurrentDetailLineIndex(a, video, safeLineIdx);
                                    int livePageIdx =
                                            resolveCurrentDetailPageIndex(
                                                    a, video, liveLineIdx, safePage);
                                    renderMobileEpisodes(
                                            a,
                                            site,
                                            video,
                                            liveLineIdx,
                                            livePageIdx,
                                            panel,
                                            remembered,
                                            discoveredSeasons,
                                            discoveredLabels);
                                });
                    }
                    renderMobileEpisodes(
                            a,
                            site,
                            video,
                            safeLineIdx,
                            safePage,
                            panel,
                            remembered,
                            discoveredSeasons,
                            discoveredLabels);
                });
        LinearLayout.LayoutParams cleanLp = new LinearLayout.LayoutParams(-2, -2);
        headerRow.addView(cleanBtn, cleanLp);

        // Sort Pill (`正序` / `倒序`) — hidden on single-episode movies
        LinearLayout sortBtn = a.row();
        sortBtn.setTag("episodes-order");
        sortBtn.setGravity(Gravity.CENTER_VERTICAL);
        sortBtn.setMinimumHeight(a.dp(48));
        sortBtn.setPadding(a.dp(11), 0, a.dp(11), 0);
        sortBtn.setMinimumWidth(a.dp(48));
        sortBtn.setBackground(
                MobileTheme.insetControl(a, MobileTheme.ohosDetailChipBg(a, false, 999f), 2, 8));
        MobileIcons.IconView sortIcon =
                MobileIcons.create(a, MobileIcons.IC_SORT, 12.5f, p.textSecondary);
        LinearLayout.LayoutParams soiLp = new LinearLayout.LayoutParams(a.dp(12.5f), a.dp(12.5f));
        soiLp.rightMargin = a.dp(4);
        sortBtn.addView(sortIcon, soiLp);
        TextView sortTv = a.text(descending ? "倒序" : "正序", 12, p.textPrimary);
        sortTv.setTypeface(null, Typeface.BOLD);
        sortBtn.addView(sortTv);
        MobileMotion.bindPress(sortBtn, 0.96f);
        sortBtn.setOnClickListener(
                v -> {
                    activeVideoDescending = !descending;
                    int targetEpIdx =
                            (selectedEpisodeIndex >= 0
                                            && selectedEpisodeIndex < total
                                            && matchesSelectedEpisodeLine(safeLineIdx, line))
                                    ? selectedEpisodeIndex
                                    : renderedActiveEpIdx;
                    int nextPage = 0;
                    if (targetEpIdx >= 0 && targetEpIdx < total) {
                        int visIdx =
                                activeVideoDescending ? (total - 1 - targetEpIdx) : targetEpIdx;
                        nextPage = visIdx / 50;
                    }
                    renderMobileEpisodes(
                            a,
                            site,
                            video,
                            safeLineIdx,
                            nextPage,
                            panel,
                            remembered,
                            discoveredSeasons,
                            discoveredLabels);
                });
        sortBtn.setVisibility(multiEpisode ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams sortLp = new LinearLayout.LayoutParams(-2, -2);
        headerRow.addView(sortBtn, sortLp);

        // All Episodes Pill — hidden on single-episode movies
        LinearLayout allGridBtn = a.row();
        allGridBtn.setTag("episodes-all-grid");
        allGridBtn.setGravity(Gravity.CENTER_VERTICAL);
        allGridBtn.setMinimumHeight(a.dp(48));
        allGridBtn.setPadding(a.dp(11), 0, a.dp(9), 0);
        allGridBtn.setMinimumWidth(a.dp(48));
        allGridBtn.setBackground(
                MobileTheme.insetControl(a, MobileTheme.ohosDetailChipBg(a, false, 999f), 2, 8));
        TextView allTv = a.text("全部 (" + total + ")", 12, p.textPrimary);
        allTv.setTypeface(null, Typeface.BOLD);
        allGridBtn.addView(allTv);
        MobileIcons.IconView allChev =
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_RIGHT, 12f, p.textSecondary);
        LinearLayout.LayoutParams achLp = new LinearLayout.LayoutParams(a.dp(12), a.dp(12));
        achLp.leftMargin = a.dp(2);
        allGridBtn.addView(allChev, achLp);
        MobileMotion.bindPress(allGridBtn, 0.96f);
        allGridBtn.setOnClickListener(
                v ->
                        showAllEpisodesDialog(
                                a,
                                site,
                                video,
                                safeLineIdx,
                                line,
                                descending,
                                renderedActiveEpIdx,
                                panel,
                                remembered,
                                discoveredSeasons,
                                discoveredLabels));
        allGridBtn.setVisibility(multiEpisode ? View.VISIBLE : View.GONE);
        headerRow.addView(allGridBtn);

        // 1b. Direct Multi-Season Selector Strip (visible whenever >= 2 seasons exist)
        LinearLayout seasonStripWrap = a.vertical();
        seasonStripWrap.setTag("detail-seasons");
        bodyHost.addView(seasonStripWrap, new LinearLayout.LayoutParams(-1, -2));
        if (discoveredSeasons.size() > 1) {
            renderSeasonStrip(
                    a,
                    site,
                    video,
                    curSeason,
                    seasonStripWrap,
                    discoveredSeasons,
                    discoveredLabels);
        }

        // 1c. Media Specification Badges Strip (honors MEDIA_BADGE_ENABLED &
        // MEDIA_BADGE_SHOW_IN_CARDS)
        if (MobileMediaBadgePacks.showInCards(a)) {
            Cms.Episode sampleEp =
                    (activeEpIdx >= 0 && activeEpIdx < total)
                            ? line.episodes.get(activeEpIdx)
                            : (total > 0 ? line.episodes.get(0) : null);
            List<MediaBadges.Badge> lineSpecBadges =
                    MobileMediaBadgePacks.extractRichBadges(
                            line.name,
                            sampleEp != null ? sampleEp.name : "",
                            sampleEp != null ? sampleEp.url : "",
                            video.remarks);
            LinearLayout specStrip =
                    MobileMediaBadgePacks.createBadgeStrip(
                            a, lineSpecBadges, null, 22, 6, p.isDark);
            if (specStrip.getChildCount() > 0) {
                HorizontalScrollView specScroll = new HorizontalScrollView(a);
                specScroll.setTag("detail-media-badges");
                specScroll.setHorizontalScrollBarEnabled(false);
                specScroll.addView(specStrip);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
                sLp.topMargin = a.dp(8);
                bodyHost.addView(specScroll, sLp);
            }
        }

        int start = safePage * 50;
        int end = Math.min(start + 50, total);
        final EpisodeSelectionState selectionState =
                new EpisodeSelectionState(
                        line.name,
                        line.lineId(),
                        safeLineIdx,
                        safePage,
                        descending,
                        site,
                        video,
                        panel,
                        remembered,
                        discoveredSeasons,
                        discoveredLabels,
                        renderAiUnlocked,
                        renderStoredCleanMode);
        SELECTION_STATES.put(bodyHost, selectionState);

        // 2. Quick Episode Number Tile Strip — pure episode locator (highlights & scrolls episode
        //    preview strip + updates main Play button; never launches playback directly!)
        final int numBouncePadV = computeEpisodePillBouncePadPx(a);
        if (multiEpisode) {
            disableClippingCompat(bodyHost);
            a.gap(
                    bodyHost,
                    Math.max(
                            0,
                            12
                                    - Math.round(
                                            numBouncePadV
                                                    / Math.max(
                                                            1f,
                                                            a.getResources()
                                                                    .getDisplayMetrics()
                                                                    .density))));
            HorizontalScrollView numScroll = new HorizontalScrollView(a);
            numScroll.setHorizontalScrollBarEnabled(false);
            disableClippingCompat(numScroll);
            numScroll.setPadding(a.dp(4), numBouncePadV, a.dp(4), numBouncePadV);
            selectionState.setNumScroll(numScroll);
            LinearLayout numRow = a.row();
            disableClippingCompat(numRow);
            numScroll.addView(numRow);
            bodyHost.addView(numScroll, new LinearLayout.LayoutParams(-1, -2));

            int pillTouchPx = resolveLiveMinTouchPx(a);
            for (int i = start; i < end; i++) {
                final int posIdx = descending ? (total - 1 - i) : i;
                final Cms.Episode ep = line.episodes.get(posIdx);
                boolean isCurrent = posIdx == activeEpIdx;

                TextView numPill =
                        a.text(
                                String.valueOf(posIdx + 1),
                                13f,
                                isCurrent ? p.accentOnFill : p.textPrimary);
                numPill.setTag("episode:" + line.name + ":" + posIdx);
                numPill.setTypeface(null, Typeface.BOLD);
                numPill.setGravity(Gravity.CENTER);
                numPill.setMinWidth(pillTouchPx);
                numPill.setMinimumWidth(pillTouchPx);
                numPill.setMinimumHeight(pillTouchPx);
                numPill.setBackground(
                        MobileTheme.insetControl(
                                a,
                                isCurrent
                                        ? MobileTheme.accentPillBg(a, 12f)
                                        : MobileTheme.tonalPillBg(a, false, 12f),
                                3,
                                4));
                numPill.setPadding(a.dp(8), 0, a.dp(8), 0);
                MobileMotion.bindTactilePress(numPill, 0.94f);
                numPill.setOnClickListener(
                        v -> {
                            awaitingExplicitReselection = false;
                            userSelectedDetailTarget = true;
                            selectedEpisodeLine = line.name == null ? "" : line.name;
                            selectedEpisodeLineId = line.lineId();
                            selectedEpisodeLineIndex = safeLineIdx;
                            selectedEpisodeIndex = posIdx;
                            activeDetailLineIndex = safeLineIdx;
                            activeDetailPage = safePage;
                            selectionState.applySelection(a, posIdx);
                            selectionState.scrollToEpisode(posIdx, true);
                            View playBtnView =
                                    a.root == null ? null : a.root.findViewWithTag("detail-play");
                            if (playBtnView instanceof Button) {
                                PrimaryPlayAction pickedAction =
                                        resolvePrimaryPlayAction(
                                                video,
                                                safeLineIdx,
                                                remembered,
                                                true,
                                                line,
                                                posIdx,
                                                renderAiUnlocked,
                                                renderStoredCleanMode);
                                if (pickedAction.resumePositionMs == 0
                                        && remembered != null
                                        && CrossSourceHistoryMerger.isEnabled(a)
                                        && !Objects.equals(remembered.site, site.key)) {
                                    int crossPos =
                                            HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                                    video, line, ep, posIdx, remembered);
                                    if (crossPos > 0) {
                                        pickedAction =
                                                new PrimaryPlayAction(
                                                        false,
                                                        pickedAction.buttonLabel,
                                                        pickedAction.line,
                                                        pickedAction.episode,
                                                        pickedAction.episodeIndex,
                                                        crossPos);
                                    }
                                }
                                bindPrimaryPlayButton(
                                        a, site, video, (Button) playBtnView, pickedAction);
                            }
                            bindTopDownloadButton(a, site, video, line, ep, posIdx, true);
                        });
                selectionState.putNumPill(posIdx, numPill);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, pillTouchPx);
                lp.rightMargin = a.dp(2);
                numRow.addView(numPill, lp);
            }
        }

        // 3. Horizontal 16:9 Landscape Episode Preview Cards
        a.gap(
                bodyHost,
                multiEpisode
                        ? Math.max(
                                4,
                                14
                                        - Math.round(
                                                numBouncePadV
                                                        / Math.max(
                                                                1f,
                                                                a.getResources()
                                                                        .getDisplayMetrics()
                                                                        .density)))
                        : 14);
        HorizontalScrollView cardScroll = new HorizontalScrollView(a);
        cardScroll.setHorizontalScrollBarEnabled(false);
        disableClippingCompat(cardScroll);
        selectionState.setCardScroll(cardScroll);
        LinearLayout cardRow = a.row();
        disableClippingCompat(cardRow);
        cardRow.setGravity(Gravity.TOP);
        cardRow.setBaselineAligned(false);
        cardScroll.addView(cardRow);
        bodyHost.addView(cardScroll, new LinearLayout.LayoutParams(-1, -2));

        float detailScreenDp =
                a.windowWidth() / Math.max(1f, a.getResources().getDisplayMetrics().density);
        int epCardWidthDp = detailScreenDp >= 720f ? 268 : (detailScreenDp >= 430f ? 248 : 232);
        int epCardWidthPx = a.dp(epCardWidthDp);
        int epCardHeightPx = Math.round(epCardWidthPx * 9f / 16f);

        final org.json.JSONObject boundWork = MobileSeriesScrape.load(a, site, video);
        final int epOffset = boundWork == null ? 0 : boundWork.optInt("offset", 0);
        final View bdView = a.root != null ? a.root.findViewWithTag("detail-backdrop") : null;
        final Bitmap currentBackdropBmp =
                bdView instanceof PortraitBackdropView
                        ? ((PortraitBackdropView) bdView).getPosterBitmap()
                        : null;
        final boolean showBadgesInCards = MobileMediaBadgePacks.showInCards(a);
        for (int i = start; i < end; i++) {
            final int posIdx = descending ? (total - 1 - i) : i;
            final Cms.Episode ep = line.episodes.get(posIdx);
            boolean isCurrent = posIdx == activeEpIdx;
            EpisodeDisplay disp =
                    parseEpisodeDisplay(
                            ep.name, posIdx + 1, renderAiUnlocked, renderStoredCleanMode);
            String eBadgeText = "E" + String.format(Locale.US, "%02d", posIdx + 1);

            LinearLayout cardWrap = a.vertical();
            cardWrap.setTag("ep-card:" + line.name + ":" + posIdx);
            MobileMotion.bindPress(cardWrap, 0.97f);
            final Runnable playEpisodeCard =
                    () -> {
                        awaitingExplicitReselection = false;
                        userSelectedDetailTarget = true;
                        selectedEpisodeLine = line.name == null ? "" : line.name;
                        selectedEpisodeLineId = line.lineId();
                        selectedEpisodeLineIndex = safeLineIdx;
                        selectedEpisodeIndex = posIdx;
                        activeDetailLineIndex = safeLineIdx;
                        activeDetailPage = safePage;
                        selectionState.applySelection(a, posIdx);
                        PrimaryPlayAction cardAction =
                                resolvePrimaryPlayAction(
                                        video,
                                        safeLineIdx,
                                        remembered,
                                        true,
                                        line,
                                        posIdx,
                                        renderAiUnlocked,
                                        renderStoredCleanMode);
                        if (cardAction.resumePositionMs == 0
                                && remembered != null
                                && CrossSourceHistoryMerger.isEnabled(a)
                                && !Objects.equals(remembered.site, site.key)) {
                            int crossPos =
                                    HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                            video, line, ep, posIdx, remembered);
                            if (crossPos > 0) {
                                cardAction =
                                        new PrimaryPlayAction(
                                                false,
                                                cardAction.buttonLabel,
                                                cardAction.line,
                                                cardAction.episode,
                                                cardAction.episodeIndex,
                                                crossPos);
                            }
                        }
                        View playBtnView =
                                a.root == null ? null : a.root.findViewWithTag("detail-play");
                        if (playBtnView instanceof Button) {
                            bindPrimaryPlayButton(a, site, video, (Button) playBtnView, cardAction);
                        }
                        bindTopDownloadButton(a, site, video, line, ep, posIdx, true);
                        a.resumeAt = cardAction.resumePositionMs;
                        if (remembered != null
                                && !Objects.equals(remembered.site, site.key)
                                && cardAction.resumePositionMs >= 5000) {
                            a.toast(
                                    "已同步跨源进度 · 从 "
                                            + PlaybackController.formatTime(
                                                    cardAction.resumePositionMs)
                                            + " 继续");
                        }
                        handleDetailEpisodeTap(a, site, video, line, ep, posIdx + 1, false);
                    };
            cardWrap.setOnClickListener(v -> playEpisodeCard.run());
            cardWrap.setOnLongClickListener(
                    v -> {
                        List<Cms.Episode> one = Collections.singletonList(ep);
                        MobileDownloads.enqueue(a, site, video, line, one);
                        return true;
                    });

            FrameLayout frame = new FrameLayout(a);
            frame.setBackground(MobileTheme.subtleBg(a, 14));
            frame.setClipToOutline(true);

            int stillEpNum = resolveEpisodeNumberForStill(ep, posIdx, epOffset, video.title);
            EpisodeStillCropView stillImg = new EpisodeStillCropView(a, posIdx, stillEpNum);
            frame.addView(stillImg, new FrameLayout.LayoutParams(-1, -1));
            TmdbService.EpisodeStill tmdbEp =
                    stillEpNum > 0 ? activeTmdbEpisodes.get(stillEpNum) : null;
            String epStillUrl = resolveEpisodeStillUrl(stillEpNum, activeTmdbEpisodes, boundWork);
            if (!epStillUrl.isEmpty()) {
                stillImg.setCustomStillBound(true);
                a.poster(epStillUrl, stillImg, false);
            } else if (currentBackdropBmp != null && !currentBackdropBmp.isRecycled()) {
                stillImg.setImageBitmap(currentBackdropBmp);
            } else if (video.poster != null && !video.poster.isEmpty()) {
                a.poster(video.poster, stillImg, false);
            }

            View cardScrim = new View(a);
            GradientDrawable scrimGd =
                    new GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[] {0x00000000, 0x990A0B0E});
            scrimGd.setCornerRadius(a.dp(14));
            cardScrim.setBackground(scrimGd);
            frame.addView(cardScrim, new FrameLayout.LayoutParams(-1, -1));

            boolean renderedPlaque = false;
            if (showBadgesInCards) {
                List<MediaBadges.Badge> cardBadges =
                        MobileMediaBadgePacks.extractRichBadges(line.name, ep.name, ep.url);
                LinearLayout cardBadgeStrip =
                        MobileMediaBadgePacks.createBadgeStrip(a, cardBadges, null, 18, 2, true);
                if (cardBadgeStrip.getChildCount() > 0) {
                    FrameLayout.LayoutParams specLp =
                            new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
                    specLp.setMargins(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
                    frame.addView(cardBadgeStrip, specLp);
                    renderedPlaque = true;
                }
            }
            if (!renderedPlaque && disp.specBadge != null && !disp.specBadge.isEmpty()) {
                TextView specTv = a.text(disp.specBadge, 10, Color.WHITE);
                specTv.setTypeface(null, Typeface.BOLD);
                specTv.setPadding(a.dp(7), a.dp(2), a.dp(7), a.dp(2));
                specTv.setBackground(a.bg(0xB30A0B0E, 6));
                FrameLayout.LayoutParams specLp =
                        new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
                specLp.setMargins(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
                frame.addView(specTv, specLp);
            }

            LinearLayout bottomBar = a.row();
            bottomBar.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout.LayoutParams bottomLp =
                    new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            bottomLp.setMargins(a.dp(9), a.dp(8), a.dp(9), a.dp(8));
            frame.addView(bottomBar, bottomLp);

            LinearLayout ePill = a.row();
            ePill.setGravity(Gravity.CENTER_VERTICAL);
            ePill.setPadding(a.dp(7), a.dp(2.5f), a.dp(7), a.dp(2.5f));
            ePill.setBackground(isCurrent ? MobileTheme.accentPillBg(a, 6) : a.bg(0xB00A0B0E, 6));
            MobileIcons.IconView epPlayIc =
                    MobileIcons.create(
                            a, MobileIcons.IC_PLAY, 9.5f, isCurrent ? p.accentOnFill : Color.WHITE);
            LinearLayout.LayoutParams epiLp = new LinearLayout.LayoutParams(a.dp(9.5f), a.dp(9.5f));
            epiLp.rightMargin = a.dp(3);
            ePill.addView(epPlayIc, epiLp);
            TextView epTagTv = a.text(eBadgeText, 10.5f, isCurrent ? p.accentOnFill : Color.WHITE);
            epTagTv.setTypeface(null, Typeface.BOLD);
            ePill.addView(epTagTv);
            bottomBar.addView(ePill);

            TextView lineLabel = a.text(line.name, 10.5f, 0xD9FFFFFF);
            lineLabel.setTypeface(null, Typeface.BOLD);
            lineLabel.setGravity(Gravity.RIGHT);
            lineLabel.setSingleLine(true);
            lineLabel.setEllipsize(TextUtils.TruncateAt.END);
            bottomBar.addView(lineLabel, new LinearLayout.LayoutParams(0, -2, 1f));

            View activeRing = new View(a);
            GradientDrawable ringGd = new GradientDrawable();
            ringGd.setColor(Color.TRANSPARENT);
            ringGd.setCornerRadius(a.dp(14));
            ringGd.setStroke(a.dp(2f), p.accent);
            activeRing.setBackground(ringGd);
            activeRing.setVisibility(isCurrent ? View.VISIBLE : View.GONE);
            frame.addView(activeRing, new FrameLayout.LayoutParams(-1, -1));

            cardWrap.addView(frame, new LinearLayout.LayoutParams(epCardWidthPx, epCardHeightPx));

            String yearPrefix =
                    (video.year != null && !video.year.trim().isEmpty())
                            ? video.year.trim() + " · "
                            : "";
            TextView subMetaTv = a.text("", 11f, p.textSecondary);
            subMetaTv.setSingleLine(true);
            subMetaTv.setEllipsize(TextUtils.TruncateAt.END);
            subMetaTv.setPadding(a.dp(2), a.dp(7), a.dp(2), 0);
            cardWrap.addView(subMetaTv);

            String fallbackHeadline =
                    !multiEpisode
                            ? disp.cleanTitle
                            : (disp.cleanTitle.startsWith("第")
                                    ? disp.cleanTitle
                                    : "第 " + (posIdx + 1) + " 集 · " + disp.cleanTitle);
            TextView headlineTv =
                    a.text(fallbackHeadline, 13.5f, isCurrent ? p.accent : p.textPrimary);
            headlineTv.setTag("ep-card-title:" + posIdx);
            headlineTv.setTypeface(null, Typeface.BOLD);
            headlineTv.setSingleLine(true);
            headlineTv.setEllipsize(TextUtils.TruncateAt.END);
            headlineTv.setPadding(a.dp(2), a.dp(2), a.dp(2), 0);
            cardWrap.addView(headlineTv);

            TextView overviewTv = a.text("", 11.5f, p.textSecondary);
            overviewTv.setTag("ep-card-overview:" + posIdx);
            overviewTv.setMaxLines(2);
            overviewTv.setEllipsize(TextUtils.TruncateAt.END);
            overviewTv.setLineSpacing(a.dp(2f), 1.0f);
            overviewTv.setPadding(a.dp(2), a.dp(3), a.dp(2), a.dp(2));
            overviewTv.setVisibility(View.GONE);
            MobileMotion.bindPress(overviewTv, 0.97f);
            cardWrap.addView(overviewTv);

            EpisodeCardHolder holder =
                    new EpisodeCardHolder(
                            cardWrap,
                            ePill,
                            epPlayIc,
                            epTagTv,
                            activeRing,
                            subMetaTv,
                            headlineTv,
                            overviewTv,
                            stillEpNum,
                            posIdx + 1,
                            multiEpisode,
                            ep.name,
                            yearPrefix,
                            disp.specBadge,
                            fallbackHeadline);
            holder.bindMetadata(a, video.title, activeTmdbEpisodes, boundWork);
            selectionState.cards.put(posIdx, holder);

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(epCardWidthPx, -2);
            cardLp.rightMargin = a.dp(12);
            cardRow.addView(cardWrap, cardLp);
        }

        // 4. Range Capsules (`1 · 50`, `51 · 100` ...) when > 50 episodes
        int groupCount = (total + 49) / 50;
        if (groupCount > 1) {
            a.gap(bodyHost, 10);
            HorizontalScrollView groupScroll = new HorizontalScrollView(a);
            groupScroll.setHorizontalScrollBarEnabled(false);
            disableClippingCompat(groupScroll);
            groupScroll.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(4));
            LinearLayout groupRow = a.row();
            disableClippingCompat(groupRow);
            groupScroll.addView(groupRow);
            for (int g = 0; g < groupCount; g++) {
                final int targetGroup = g;
                boolean selectedGroup = g == safePage;
                int gStart = g * 50 + 1;
                int gEnd = Math.min(total, (g + 1) * 50);
                String label =
                        descending
                                ? (total - g * 50) + " · " + Math.max(1, total - gEnd + 1)
                                : gStart + " · " + gEnd;
                TextView tab = a.text(label, 12.5f, selectedGroup ? p.accentOnFill : p.textPrimary);
                tab.setTypeface(null, Typeface.BOLD);
                tab.setPadding(a.dp(15), a.dp(6), a.dp(15), a.dp(6));
                tab.setBackground(
                        selectedGroup
                                ? MobileTheme.accentPillBg(a, 999)
                                : MobileTheme.subtleBg(a, 999));
                MobileMotion.bindPress(tab, 0.94f);
                tab.setOnClickListener(
                        v ->
                                renderMobileEpisodes(
                                        a,
                                        site,
                                        video,
                                        safeLineIdx,
                                        targetGroup,
                                        panel,
                                        remembered,
                                        discoveredSeasons,
                                        discoveredLabels));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = a.dp(8);
                groupRow.addView(tab, lp);
            }
            bodyHost.addView(groupScroll, new LinearLayout.LayoutParams(-1, -2));
        }

        if (activeEpIdx >= 0 && (activeEpIdx > 0 || lineMatchesBookmark)) {
            selectionState.scrollToEpisode(activeEpIdx, false);
        }

        restoreScrollAfterLayout(a, savedScrollY);
    }

    /**
     * HarmonyOS {@code _OhosDetailSelector} 0dp/weight=1 cell inside {@code _ohosRouteDeck}:
     * top caption + bold single-line ellipsized value + trailing down chevron. Guaranteed zero
     * horizontal text overflow regardless of site/line name length or system font scale.
     */
    private static LinearLayout buildOhosRouteSelectorCell(
            MainActivity a,
            MobileTheme.Palette p,
            String cellTag,
            String captionTag,
            String valueTag,
            String chevronTag,
            String captionText,
            String valueText,
            Runnable onClick) {
        LinearLayout cell = a.row();
        if (cellTag != null) cell.setTag(cellTag);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setMinimumHeight(a.dp(52));
        cell.setPadding(a.dp(12), a.dp(9), a.dp(10), a.dp(9));

        LinearLayout col = a.vertical();
        TextView capTv = a.text(captionText, 11f, p.textSecondary);
        if (captionTag != null) capTv.setTag(captionTag);
        capTv.setSingleLine(true);
        capTv.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(capTv, new LinearLayout.LayoutParams(-1, -2));

        TextView valTv = a.text(valueText, 13.5f, p.textPrimary);
        if (valueTag != null) valTv.setTag(valueTag);
        valTv.setTypeface(null, Typeface.BOLD);
        valTv.setSingleLine(true);
        valTv.setEllipsize(TextUtils.TruncateAt.END);
        valTv.setPadding(0, a.dp(2.5f), 0, 0);
        col.addView(valTv, new LinearLayout.LayoutParams(-1, -2));
        cell.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

        MobileIcons.IconView chev =
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_DOWN, 11.5f, p.textTertiary);
        if (chevronTag != null) chev.setTag(chevronTag);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(a.dp(11.5f), a.dp(11.5f));
        cLp.leftMargin = a.dp(4);
        cell.addView(chev, cLp);

        MobileMotion.bindTactilePress(cell, 0.96f);
        if (onClick != null) {
            cell.setOnClickListener(v -> onClick.run());
        }
        return cell;
    }

    /**
     * Direct line-switcher bottom sheet for the active source when tapping the right-hand
     * {@code [线路 (M) ▾]} segment of the HarmonyOS Route Deck, with a 1-tap header action to open
     * the multi-depot / multi-source switcher.
     */
    private static void showCurrentSourceLineSheet(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            int currentLineIndex,
            LinearLayout panel,
            WatchHistory.Entry remembered,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels) {
        if (video == null || video.lines == null || video.lines.isEmpty()) {
            showLinePickerSheet(
                    a,
                    site,
                    video,
                    currentLineIndex,
                    panel,
                    remembered,
                    discoveredSeasons,
                    discoveredLabels);
            return;
        }
        renderDirectLineBottomSheet(
                a,
                site,
                video,
                currentLineIndex,
                panel,
                remembered,
                discoveredSeasons,
                discoveredLabels);
    }

    private static void showLinePickerSheet(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            int currentLineIndex,
            LinearLayout panel,
            WatchHistory.Entry remembered,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels) {
        if (activeRouteSession != null && activeRouteSession.isAlive()) {
            MobileDetailRoutePicker.showPopover(
                    a,
                    activeRouteSession,
                    site,
                    video,
                    currentLineIndex,
                    (mSite, mVideo, mLine) -> {
                        if (mSite != null
                                && site != null
                                && Objects.equals(mSite.key, site.key)
                                && mVideo == video) {
                            openLineManagementSheet(
                                    a,
                                    site,
                                    video,
                                    mLine,
                                    currentLineIndex,
                                    panel,
                                    remembered,
                                    discoveredSeasons,
                                    discoveredLabels);
                        } else if (mSite != null && mVideo != null && mLine != null) {
                            PlaybackLineRules.showManageLineSheet(
                                    a, mSite, mVideo, mLine, () -> {});
                        }
                    });
            return;
        }
        renderDirectLineBottomSheet(
                a,
                site,
                video,
                currentLineIndex,
                panel,
                remembered,
                discoveredSeasons,
                discoveredLabels);
    }

    private static void renderDirectLineBottomSheet(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            int currentLineIndex,
            LinearLayout panel,
            WatchHistory.Entry remembered,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] handleRef = {null};

        LinearLayout list = a.vertical();
        list.setPadding(0, a.dp(2), 0, a.dp(4));
        int hairlinePx = MobileTheme.hairlinePx(a);

        for (int i = 0; i < video.lines.size(); i++) {
            final int idx = i;
            final Cms.Line cand = video.lines.get(i);
            boolean active = idx == currentLineIndex;

            LinearLayout optRow = a.row();
            optRow.setGravity(Gravity.CENTER_VERTICAL);
            optRow.setMinimumHeight(a.dp(50));
            optRow.setPadding(a.dp(15), a.dp(12), a.dp(15), a.dp(12));
            if (active) {
                optRow.setBackground(MobileTheme.tonalPillBg(a, true, 14f));
                MobileMotion.bindTactilePress(optRow, 0.982f);
            } else {
                MobileSectionGroup.bindPressHighlight(optRow, p.bgPressed);
            }

            LinearLayout info = a.vertical();
            TextView lName = a.text(cand.name, 15f, active ? p.accent : p.textPrimary);
            lName.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            lName.setSingleLine(true);
            lName.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(lName);

            TextView lMeta =
                    a.text("共 " + cand.episodes.size() + " 集 · " + site.name, 12f, p.textSecondary);
            lMeta.setPadding(0, a.dp(2), 0, 0);
            info.addView(lMeta);
            optRow.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

            if (active) {
                MobileIcons.IconView check =
                        MobileIcons.create(a, MobileIcons.IC_CHECK, 18f, p.accent);
                check.setStrokeWidthUnits(2.3f);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(18), a.dp(18));
                clp.leftMargin = a.dp(12);
                optRow.addView(check, clp);
            }

            TextView manageLineBtn = a.text("管理", 12f, p.textSecondary);
            manageLineBtn.setTag("line-picker-manage:" + cand.lineId());
            manageLineBtn.setPadding(a.dp(10), a.dp(5), a.dp(10), a.dp(5));
            manageLineBtn.setBackground(MobileTheme.pillBg(a, false, 999));
            MobileMotion.bindPress(manageLineBtn, 0.92f);
            Runnable openLineManage =
                    () -> {
                        if (handleRef[0] != null) handleRef[0].dismiss();
                        openLineManagementSheet(
                                a,
                                site,
                                video,
                                cand,
                                currentLineIndex,
                                panel,
                                remembered,
                                discoveredSeasons,
                                discoveredLabels);
                    };
            manageLineBtn.setOnClickListener(v -> openLineManage.run());
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
            mlp.leftMargin = a.dp(10);
            optRow.addView(manageLineBtn, mlp);

            optRow.setOnClickListener(
                    v -> {
                        if (handleRef[0] != null) handleRef[0].dismiss();
                        awaitingExplicitReselection = false;
                        userSelectedDetailTarget = true;
                        userExplicitlySwitchedLine = true;
                        selectedEpisodeLine = cand.name == null ? "" : cand.name;
                        selectedEpisodeLineId = cand.lineId();
                        selectedEpisodeLineIndex = idx;
                        selectedEpisodeIndex = -1;
                        a.prefs.edit().putString(Prefs.PREFERRED_LINE, cand.rawName()).apply();
                        int initSwitchPage =
                                resolveInitialPageForLineSwitch(
                                        a, site, video, cand, remembered, activeVideoDescending);
                        renderMobileEpisodes(
                                a,
                                site,
                                video,
                                idx,
                                initSwitchPage,
                                panel,
                                remembered,
                                discoveredSeasons,
                                discoveredLabels);
                    });
            optRow.setOnLongClickListener(
                    v -> {
                        openLineManage.run();
                        return true;
                    });
            list.addView(optRow, new LinearLayout.LayoutParams(-1, -2));

            boolean nextActive = (i + 1) == currentLineIndex;
            if (i + 1 < video.lines.size() && !active && !nextActive) {
                View divider = new View(a);
                divider.setBackgroundColor(p.hairline);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, hairlinePx);
                dlp.leftMargin = a.dp(14);
                dlp.rightMargin = a.dp(14);
                list.addView(divider, dlp);
            }
        }

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "切换播放线路",
                        "当前共 " + video.lines.size() + " 条可用线路",
                        (activeRouteSession != null && activeRouteSession.isAlive())
                                ? "切换片源"
                                : "跨源搜索",
                        () -> {
                            if (handleRef[0] != null) handleRef[0].dismiss();
                            if (activeRouteSession != null && activeRouteSession.isAlive()) {
                                showLinePickerSheet(
                                        a,
                                        site,
                                        video,
                                        currentLineIndex,
                                        panel,
                                        remembered,
                                        discoveredSeasons,
                                        discoveredLabels);
                            } else {
                                a.crossSearch(Cms.searchTitle(video));
                            }
                        },
                        list,
                        true);
    }

    private static void showSeasonPickerDialog(
            MainActivity a,
            Cms.Site site,
            Cms.Video currentVideo,
            SeasonMeta curSeason,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels) {
        final List<Integer> seasonNums = new ArrayList<>(discoveredSeasons.keySet());
        String[] items = new String[seasonNums.size()];
        int checkedIdx = 0;
        for (int i = 0; i < seasonNums.size(); i++) {
            int sNum = seasonNums.get(i);
            Cms.Video vid = discoveredSeasons.get(sNum);
            String sLabel = discoveredLabels.get(sNum);
            String rem =
                    (vid != null && vid.remarks != null && !vid.remarks.trim().isEmpty())
                            ? " · " + vid.remarks.trim()
                            : "";
            items[i] = sLabel + "  (" + (vid != null ? vid.title : currentVideo.title) + rem + ")";
            if ((vid != null && Objects.equals(vid.id, currentVideo.id))
                    || sNum == curSeason.seasonNumber) {
                checkedIdx = i;
            }
        }
        String title = seasonNums.size() > 1 ? "选择季数（共 " + seasonNums.size() + " 季）" : "选择季数";
        UiWidgets.showDrawerPicker(
                a,
                title,
                "切换同系列关联季数",
                items,
                checkedIdx,
                which -> {
                    int sNum = seasonNums.get(which);
                    Cms.Video target = discoveredSeasons.get(sNum);
                    if (target != null && !Objects.equals(target.id, currentVideo.id)) {
                        show(a, site, target, null);
                    }
                });
    }

    private static void showAllEpisodesDialog(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            int lineIndex,
            Cms.Line line,
            boolean descending,
            int fallbackActiveEpIdx,
            LinearLayout panel,
            WatchHistory.Entry remembered,
            Map<Integer, Cms.Video> discoveredSeasons,
            Map<Integer, String> discoveredLabels) {
        MobileTheme.Palette p = MobileTheme.of(a);
        int total = line.episodes.size();
        LinearLayout grid = a.vertical();
        disableClippingCompat(grid);
        grid.setPadding(a.dp(2), a.dp(6), a.dp(2), a.dp(10));

        final Dialog[] dlgRef = {null};

        final boolean gridAiUnlocked = !a.isTvDevice() && AiBetaGate.isUnlocked(a);
        final boolean gridScrapeDisabled = MobileSeriesScrape.isScrapeDisabled(a, site, video);
        final int gridStoredCleanMode =
                !a.isTvDevice()
                        ? (gridScrapeDisabled
                                ? 1
                                : a.mobilePrefs().getInt(Prefs.EPISODE_CLEAN_MODE, 0))
                        : 0;
        float detailScreenDp =
                a.windowWidth() / Math.max(1f, a.getResources().getDisplayMetrics().density);
        int epCardWidthDp = detailScreenDp >= 720f ? 268 : (detailScreenDp >= 430f ? 248 : 232);
        int epCardWidthPx = a.dp(epCardWidthDp);
        int epCardHeightPx = Math.round(epCardWidthPx * 9f / 16f);

        final org.json.JSONObject boundWork = MobileSeriesScrape.load(a, site, video);
        final int epOffset = boundWork == null ? 0 : boundWork.optInt("offset", 0);
        boolean hasRichEpisodeMeta = false;
        if (total > 1 && (!activeTmdbEpisodes.isEmpty() || boundWork != null)) {
            for (int i = 0; i < Math.min(20, total); i++) {
                Cms.Episode sampleEp = line.episodes.get(i);
                int epNum = resolveEpisodeNumberForStill(sampleEp, i, epOffset, video.title);
                String t =
                        resolveEpisodeDisplayTitle(
                                epNum,
                                "",
                                true,
                                activeTmdbEpisodes,
                                boundWork,
                                video.title,
                                sampleEp != null ? sampleEp.name : "");
                String ov =
                        resolveEpisodeDisplayOverview(
                                epNum,
                                activeTmdbEpisodes,
                                boundWork,
                                video.title,
                                sampleEp != null ? sampleEp.name : "");
                if (!t.isEmpty() || !ov.isEmpty()) {
                    hasRichEpisodeMeta = true;
                    break;
                }
            }
        }
        boolean hasLongTitles = false;
        if (!hasRichEpisodeMeta) {
            for (int i = 0; i < Math.min(12, total); i++) {
                EpisodeDisplay sample =
                        parseEpisodeDisplay(
                                line.episodes.get(i).name,
                                i + 1,
                                gridAiUnlocked,
                                gridStoredCleanMode);
                if (sample.cleanTitle != null && sample.cleanTitle.length() > 11) {
                    hasLongTitles = true;
                    break;
                }
            }
        }
        float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
        float sheetAvailDp = Math.min(520f, Math.max(280f, a.windowWidth() / density - 36f));
        int cols =
                MobileLargeScreenPolicy.detailEpisodeColumns(
                        sheetAvailDp, hasRichEpisodeMeta, hasLongTitles);
        final int precomputedGridMatchedIdx =
                (selectedEpisodeIndex >= 0
                                && selectedEpisodeIndex < total
                                && matchesSelectedEpisodeLine(lineIndex, line))
                        ? selectedEpisodeIndex
                        : (fallbackActiveEpIdx >= 0 && fallbackActiveEpIdx < total
                                ? fallbackActiveEpIdx
                                : -1);
        LinearLayout currentRow = null;
        for (int i = 0; i < total; i++) {
            final int visualIdx = i;
            final int posIdx = descending ? (total - 1 - i) : i;
            final Cms.Episode ep = line.episodes.get(posIdx);
            boolean isCurrent = (posIdx == precomputedGridMatchedIdx);
            EpisodeDisplay disp =
                    parseEpisodeDisplay(ep.name, posIdx + 1, gridAiUnlocked, gridStoredCleanMode);
            if (hasRichEpisodeMeta) {
                int epNum = resolveEpisodeNumberForStill(ep, posIdx, epOffset, video.title);
                TmdbService.EpisodeStill tmdbEp = epNum > 0 ? activeTmdbEpisodes.get(epNum) : null;
                String epTitle =
                        resolveEpisodeDisplayTitle(
                                epNum,
                                disp.cleanTitle,
                                total > 1,
                                activeTmdbEpisodes,
                                boundWork,
                                video.title,
                                ep.name);
                String epOverview =
                        resolveEpisodeDisplayOverview(
                                epNum, activeTmdbEpisodes, boundWork, video.title, ep.name);

                LinearLayout rowCard = a.vertical();
                rowCard.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
                rowCard.setBackground(
                        isCurrent
                                ? MobileTheme.outlinedBg(a, p.accentSoft, p.accent, 12)
                                : MobileTheme.subtleBg(a, 12));
                MobileMotion.bindPress(rowCard, 0.97f);

                LinearLayout topLine = a.row();
                topLine.setGravity(Gravity.CENTER_VERTICAL);
                TextView badge =
                        a.text(
                                "E"
                                        + String.format(
                                                Locale.US,
                                                "%02d",
                                                epNum > 0 ? epNum : (posIdx + 1)),
                                11f,
                                isCurrent ? p.accentOnFill : p.textSecondary);
                badge.setTypeface(null, Typeface.BOLD);
                badge.setPadding(a.dp(7), a.dp(2.5f), a.dp(7), a.dp(2.5f));
                badge.setBackground(
                        isCurrent ? MobileTheme.accentPillBg(a, 6) : MobileTheme.cardBg(a, 6));
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
                bLp.rightMargin = a.dp(8);
                topLine.addView(badge, bLp);

                TextView titleTv = a.text(epTitle, 13.5f, isCurrent ? p.accent : p.textPrimary);
                titleTv.setTypeface(null, Typeface.BOLD);
                titleTv.setSingleLine(true);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                topLine.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

                if (tmdbEp != null && tmdbEp.runtimeMinutes > 0) {
                    TextView rt = a.text(tmdbEp.runtimeMinutes + "分钟", 11f, p.textSecondary);
                    rt.setPadding(a.dp(6), 0, 0, 0);
                    topLine.addView(rt);
                }
                rowCard.addView(topLine, new LinearLayout.LayoutParams(-1, -2));

                if (!epOverview.isEmpty()) {
                    TextView ovTv = a.text(epOverview, 12f, p.textSecondary);
                    ovTv.setMaxLines(2);
                    ovTv.setEllipsize(TextUtils.TruncateAt.END);
                    ovTv.setLineSpacing(a.dp(2f), 1.0f);
                    ovTv.setPadding(0, a.dp(5), 0, 0);
                    rowCard.addView(ovTv, new LinearLayout.LayoutParams(-1, -2));
                }

                rowCard.setOnClickListener(
                        v -> {
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                            awaitingExplicitReselection = false;
                            userSelectedDetailTarget = true;
                            selectedEpisodeLine = line.name == null ? "" : line.name;
                            selectedEpisodeLineId = line.lineId();
                            selectedEpisodeLineIndex = lineIndex;
                            selectedEpisodeIndex = posIdx;
                            int targetPage = visualIdx / 50;
                            renderMobileEpisodes(
                                    a,
                                    site,
                                    video,
                                    lineIndex,
                                    targetPage,
                                    panel,
                                    remembered,
                                    discoveredSeasons,
                                    discoveredLabels);
                        });
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                rLp.setMargins(a.dp(2), a.dp(4), a.dp(2), a.dp(4));
                grid.addView(rowCard, rLp);
                continue;
            }
            if (i % cols == 0) {
                currentRow = a.row();
                disableClippingCompat(currentRow);
                grid.addView(currentRow, new LinearLayout.LayoutParams(-1, -2));
            }
            TextView cell = a.text(disp.cleanTitle, 13, isCurrent ? p.accentOnFill : p.textPrimary);
            cell.setTypeface(null, isCurrent ? Typeface.BOLD : Typeface.NORMAL);
            cell.setGravity(cols == 1 ? Gravity.CENTER_VERTICAL : Gravity.CENTER);
            cell.setSingleLine(true);
            cell.setEllipsize(TextUtils.TruncateAt.END);
            cell.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
            cell.setBackground(
                    isCurrent ? MobileTheme.accentPillBg(a, 11) : MobileTheme.pillBg(a, false, 11));
            MobileMotion.bindPress(cell, 0.94f);
            cell.setOnClickListener(
                    v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        awaitingExplicitReselection = false;
                        userSelectedDetailTarget = true;
                        selectedEpisodeLine = line.name == null ? "" : line.name;
                        selectedEpisodeLineId = line.lineId();
                        selectedEpisodeLineIndex = lineIndex;
                        selectedEpisodeIndex = posIdx;
                        int targetPage = visualIdx / 50;
                        renderMobileEpisodes(
                                a,
                                site,
                                video,
                                lineIndex,
                                targetPage,
                                panel,
                                remembered,
                                discoveredSeasons,
                                discoveredLabels);
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
            lp.setMargins(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
            currentRow.addView(cell, lp);
        }
        if (!hasRichEpisodeMeta && currentRow != null && total % cols != 0) {
            for (int pad = total % cols; pad < cols; pad++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
                lp.setMargins(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
                currentRow.addView(new View(a), lp);
            }
        }
        dlgRef[0] =
                MobileBottomSheet.show(
                        a,
                        "全部剧集 · " + line.name,
                        "共 " + total + " 集 · 点击定位至对应剧集卡片",
                        null,
                        null,
                        grid,
                        true);
    }

    private static void renderSeasonStrip(
            MainActivity a,
            Cms.Site site,
            Cms.Video currentVideo,
            SeasonMeta curMeta,
            LinearLayout seasonStripWrap,
            Map<Integer, Cms.Video> bySeason,
            Map<Integer, String> labels) {
        MobileTheme.Palette p = MobileTheme.of(a);
        seasonStripWrap.removeAllViews();
        disableClippingCompat(seasonStripWrap);
        a.gap(seasonStripWrap, 7);
        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        disableClippingCompat(hsv);
        hsv.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(4));
        LinearLayout row = a.row();
        disableClippingCompat(row);
        hsv.addView(row);
        seasonStripWrap.addView(hsv, new LinearLayout.LayoutParams(-1, -2));

        for (final Integer sNum : bySeason.keySet()) {
            final Cms.Video targetVid = bySeason.get(sNum);
            String sLabel = labels.get(sNum);
            boolean active =
                    (targetVid != null && Objects.equals(targetVid.id, currentVideo.id))
                            || sNum == curMeta.seasonNumber;
            TextView pill = a.text(sLabel, 12.5f, active ? p.accentOnFill : p.textPrimary);
            pill.setTag("detail-season:" + sNum);
            pill.setTypeface(null, Typeface.BOLD);
            pill.setPadding(a.dp(14), a.dp(5), a.dp(14), a.dp(5));
            pill.setBackground(
                    active ? MobileTheme.accentPillBg(a, 999) : MobileTheme.subtleBg(a, 999));
            MobileMotion.bindPress(pill, 0.94f);
            pill.setOnClickListener(
                    v -> {
                        if (targetVid != null && !Objects.equals(targetVid.id, currentVideo.id)) {
                            show(a, site, targetVid, null);
                        }
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(32));
            lp.rightMargin = a.dp(8);
            row.addView(pill, lp);
        }
    }

    static final class SeasonMeta {
        final String baseTitle;
        final int seasonNumber;
        final String seasonLabel;
        final boolean explicit;

        SeasonMeta(String baseTitle, int seasonNumber, String seasonLabel, boolean explicit) {
            this.baseTitle = baseTitle;
            this.seasonNumber = seasonNumber;
            this.seasonLabel = seasonLabel;
            this.explicit = explicit;
        }
    }

    static int parseChineseNumber(String raw) {
        return SeasonParser.parseChineseNumber(raw);
    }

    static SeasonMeta parseSeasonMeta(String rawTitle) {
        SeasonParser.SeasonMeta sm = SeasonParser.parseSeasonMeta(rawTitle);
        return new SeasonMeta(sm.baseTitle, sm.seasonNumber, sm.seasonLabel, sm.explicit);
    }

    static void updateRatingBadges(
            TextView doubanBadge, TextView rtBadge, Cms.Video v, double resolvedDouban) {
        updateRatingBadges(doubanBadge, rtBadge, v, resolvedDouban, -1);
    }

    static void updateRatingBadges(
            TextView doubanBadge,
            TextView rtBadge,
            Cms.Video v,
            double resolvedDouban,
            int resolvedRtPercent) {
        ImmersivePoster.Ratings local = ImmersivePoster.extractImmediateRatings(v);
        double dbScore = resolvedDouban >= 2.0 ? resolvedDouban : local.douban;
        int rtPct = resolvedRtPercent > 0 ? resolvedRtPercent : local.rtPercent;
        if (dbScore >= 2.0 && dbScore <= 9.9) {
            doubanBadge.setText(String.format(Locale.US, "豆瓣 %.1f", dbScore));
            doubanBadge.setVisibility(View.VISIBLE);
        } else {
            doubanBadge.setText("");
            doubanBadge.setVisibility(View.GONE);
        }
        if (rtPct >= 1 && rtPct <= 100) {
            rtBadge.setText("烂番茄 " + rtPct + "%");
            rtBadge.setVisibility(View.VISIBLE);
        } else {
            rtBadge.setText("");
            rtBadge.setVisibility(View.GONE);
        }
    }

    private static String normalizeBaseKey(String s) {
        return SeasonParser.normalizeBaseKey(s);
    }

    private static boolean updateSeasonControlsInPlace(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video currentVideo,
            final LinearLayout episodePanel,
            final SeasonMeta curMeta,
            final Map<Integer, Cms.Video> bySeason,
            final Map<Integer, String> labels) {
        if (episodePanel == null || bySeason.size() < 2) return false;
        View stripView = episodePanel.findViewWithTag("detail-seasons");
        View pickerView = episodePanel.findViewWithTag("detail-season-picker");
        if (!(stripView instanceof LinearLayout) || !(pickerView instanceof LinearLayout)) {
            return false;
        }
        renderSeasonStrip(
                a, site, currentVideo, curMeta, (LinearLayout) stripView, bySeason, labels);
        LinearLayout seasonBtn = (LinearLayout) pickerView;
        MobileTheme.Palette p = MobileTheme.of(a);
        seasonBtn.removeAllViews();
        TextView seasonTitle = a.text(curMeta.seasonLabel, 18, p.textPrimary);
        seasonTitle.setTypeface(null, Typeface.BOLD);
        seasonBtn.addView(seasonTitle);

        TextView countBadge = a.text("共" + bySeason.size() + "季", 10.5f, p.textSecondary);
        countBadge.setTypeface(null, Typeface.BOLD);
        countBadge.setPadding(a.dp(7), a.dp(2), a.dp(7), a.dp(2));
        countBadge.setBackground(MobileTheme.subtleBg(a, 999));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-2, -2);
        cbLp.leftMargin = a.dp(6);
        seasonBtn.addView(countBadge, cbLp);

        MobileIcons.IconView seasonChev =
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_DOWN, 14f, p.textSecondary);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
        scLp.leftMargin = a.dp(4);
        seasonBtn.addView(seasonChev, scLp);

        seasonBtn.setOnClickListener(
                v -> showSeasonPickerDialog(a, site, currentVideo, curMeta, bySeason, labels));
        return true;
    }

    static void populateRelatedSeasons(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video currentVideo,
            final LinearLayout episodePanel,
            final int currentLineIdx,
            final int currentPageIdx,
            final WatchHistory.Entry remembered,
            final Map<Integer, Cms.Video> bySeason,
            final Map<Integer, String> labels) {
        final SeasonMeta curMeta = parseSeasonMeta(currentVideo.title);
        if (!curMeta.explicit) return;
        final String baseKey = normalizeBaseKey(curMeta.baseTitle);
        if (baseKey.isEmpty()) return;
        final int ticket = a.generation;
        a.submitPage(
                () -> {
                    try {
                        List<Cms.Video> found =
                                Cms.listing(
                                                SourceController.engine(a, site)
                                                        .search(curMeta.baseTitle, 1))
                                        .videos;
                        if (found == null || found.isEmpty()) return;
                        final Map<Integer, Cms.Video> foundSeasons = new TreeMap<>();
                        final Map<Integer, String> foundLabels = new TreeMap<>();
                        for (Cms.Video cand : found) {
                            if (cand == null || cand.title == null) continue;
                            SeasonMeta candMeta = parseSeasonMeta(cand.title);
                            if (!baseKey.equals(normalizeBaseKey(candMeta.baseTitle))) continue;
                            if (!curMeta.explicit
                                    && !candMeta.explicit
                                    && !Objects.equals(cand.id, currentVideo.id)) {
                                continue;
                            }
                            if (!foundSeasons.containsKey(candMeta.seasonNumber)) {
                                foundSeasons.put(candMeta.seasonNumber, cand);
                                foundLabels.put(candMeta.seasonNumber, candMeta.seasonLabel);
                            }
                        }
                        if (foundSeasons.isEmpty()) return;
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || a.isDestroyed()
                                            || ticket != a.generation
                                            || episodePanel == null
                                            || !episodePanel.isAttachedToWindow()) return;
                                    boolean added = false;
                                    for (Map.Entry<Integer, Cms.Video> entry :
                                            foundSeasons.entrySet()) {
                                        Integer sNum = entry.getKey();
                                        if (!bySeason.containsKey(sNum)) {
                                            bySeason.put(sNum, entry.getValue());
                                            labels.put(sNum, foundLabels.get(sNum));
                                            added = true;
                                        }
                                    }
                                    if (!added || bySeason.size() < 2) return;
                                    if (updateSeasonControlsInPlace(
                                            a,
                                            site,
                                            currentVideo,
                                            episodePanel,
                                            curMeta,
                                            bySeason,
                                            labels)) {
                                        return;
                                    }
                                    int liveLineIdx =
                                            resolveCurrentDetailLineIndex(
                                                    a, currentVideo, currentLineIdx);
                                    int livePageIdx =
                                            resolveCurrentDetailPageIndex(
                                                    a, currentVideo, liveLineIdx, currentPageIdx);
                                    renderMobileEpisodes(
                                            a,
                                            site,
                                            currentVideo,
                                            liveLineIdx,
                                            livePageIdx,
                                            episodePanel,
                                            remembered,
                                            bySeason,
                                            labels);
                                });
                    } catch (Exception ignored) {
                    }
                });
    }
}
