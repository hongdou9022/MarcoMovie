package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.json.*;

import java.util.*;

/**
 * Dedicated global search page with the two-column TV layout and a local remote-control keyboard.
 */
public final class GlobalSearchScreen implements AutoCloseable {
    // Apple TV dark static palette (zero runtime blur, sculpted glass hairlines for 3m viewing)
    private static final int BG_PAGE = TvV17Theme.BACKGROUND;
    private static final int BG_PAGE_BOTTOM = 0xff090b10;
    private static final int BG_PANEL = 0xff161c26;
    private static final int BG_PANEL_BOTTOM = 0xff0e121a;
    private static final int BORDER_PANEL = 0x14ffffff;
    private static final int BG_FIELD = 0xff10141c;
    private static final int BG_FIELD_FOCUS = 0xff1b222e;
    private static final int BG_PILL_SELECTED = 0xfff5f5f7;
    private static final int BG_KEY = 0xff1e2531;
    private static final int BG_KEY_SELECTED = 0x34ffffff;
    private static final int BG_FILTER = 0xff181e29;
    private static final int BG_FILTER_SELECTED = 0x34ffffff;
    private static final int BORDER_FILTER_SELECTED = 0x58f5f5f7;
    private static final int BG_HOT_CARD = 0xff161c26;
    private static final int BORDER_HOT_CARD = 0x12ffffff;
    private static final int TEXT_PRIMARY = TvV17Theme.TEXT;
    private static final int TEXT_SECONDARY = 0xffa4b5cc;
    private static final int TEXT_MUTED = 0xff7b8ca3;
    private static final int TEXT_ON_LIGHT = TvV17Theme.FOCUS_TEXT;

    final MainActivity a;
    final String initial;
    PinyinKeyboardModel keyboard;
    EditText input;
    TextView composition, status;
    boolean syncingInput, imeActive, imeSoftInputConfirmed, imeNudgePosted;
    int imeConnectionDepth, imeNudgeCount;
    Runnable pendingImeRead;

    private interface ImeEdit {
        boolean run();
    }

    private static final int[] IME_RETRY_DELAYS_MS = {120, 200, 320, 480, 680};

    long lastInputClickMs;
    private int imeShowGeneration;
    boolean resultPrivateMode;
    TvSearchContext pageContext;
    boolean contextDiscarded;
    final TvSearchPageSlot pageRequests = new TvSearchPageSlot();
    String pageFailureSource = "", pageFailureReason = "";
    final List<Cms.Site> searchSites = new ArrayList<>();
    private int excludedBySourceCheck;
    final Map<String, Integer> sourceScroll = new HashMap<>(), sourceLimits = new HashMap<>();
    final Map<String, Integer> sourceScrollPos = new HashMap<>(),
            sourceScrollOffset = new HashMap<>();
    final Map<String, String> sourceFocus = new HashMap<>();
    Runnable pendingInputClick;
    LinearLayout candidates, keys, resultBody, sourceFilters;
    SearchCoordinator coordinator, retryCoordinator;
    TvSearchBudget.BatchHandoff activeBatchHandoff, activeRetryHandoff;
    int sourceCount, columns = 4;
    Button retrySource;
    boolean closed;
    int pageTicket,
            searchSerial,
            filterSwitchSerial,
            candidatePage,
            finished,
            failed,
            timedOut,
            busy,
            matched;
    long searchMultiSourceRev;
    String activeFilter = "", activeSearchGroup = "", submitted = "", edited = "";
    String lastLeftFocusTag = "primary";
    boolean userMovedRightPaneFocus, suppressFilterFocusTrack, suppressGlobalCollapseSync;
    Boolean lowRamTvCached;
    String lastAllCountKey = "";
    int lastAllCountValue = 0;
    List<TvSearchMatcher.Hit> lastAllRankedHits;
    TvSearchImeState imeDraft = new TvSearchImeState();
    Runnable pendingSearch, pendingRender;
    java.util.concurrent.Future<?> suggestionWork;
    java.util.concurrent.Future<?> onlineSuggestWork;
    Runnable pendingOnlineSuggest;
    int suggestionSerial;
    int onlineSuggestSerial;
    int renderedSuggestionTicket = -1;
    String suggestedQuery;
    String lastRenderedSuggestionQuery = "";
    List<String> lastRenderedSuggestionValues = Collections.emptyList();
    HorizontalScrollView suggestionScroll;
    LinearLayout titleSuggestions;
    HorizontalScrollView tvLeftSuggestionScroll;
    LinearLayout tvLeftSuggestions;
    LinearLayout tvReservedSuggestZone;
    FrameLayout tvPinyinSlot;
    TextView tvPinyinIdleHint;
    GradientDrawable tvCompositionBadgeBg;
    TvLeftKeyboardMetrics tvLeftMetrics;
    HorizontalScrollView filterScrollView;
    final Map<String, Button> filterButtons = new LinkedHashMap<>();
    final Map<String, GradientDrawable> filterBgs = new HashMap<>();
    final Map<String, FocusMotion.SpringHandle> filterSprings = new HashMap<>();
    final Map<String, String> filterNames = new HashMap<>();
    final Map<String, String> renderedFilterLabels = new HashMap<>();
    final Map<String, Integer> renderedFilterStates = new HashMap<>();
    final Set<String> displayed = new LinkedHashSet<>();
    final List<TvSearchBudget.ProtectedItem> displayedItems = new ArrayList<>();
    LinearLayout resultGrid, lastRow;
    TextView emptyResult, resultHint;
    TextView tvHeaderTitle, tvHeaderMeta, tvTopHint, tvCollapseBubble;
    TvScrollView tvLeftPanel;
    LinearLayout tvRightPanel;
    LinearLayout tvInputCapsule;
    GradientDrawable tvInputCapsuleBg;
    View tvSearchGlyph;
    View tvVoiceIconBtn, tvQrIconBtn;
    Runnable pendingHideCollapseBubble;
    boolean tvLeftCollapsed;
    boolean shownOnce;
    boolean pendingRestoredResultFocus;
    boolean hasTitleSuggestionsMatched;
    private android.animation.ValueAnimator splitMotion;
    private float splitProgress;
    private int leftFocusMode;
    float tvContentWidthDp;
    float tvFontScale = 1f;
    int tvExpandedLeftWidthDp;
    int tvExpandedSplitGapDp;
    int tvSplitHeightPx;
    int tvRightChromePx;
    int tvCardChromePx;
    int tvCellOuterMarginPx;
    Button moreResults,
            retryAllBtn,
            groupScopeBtn,
            exactMatchBtn,
            vodModeBtn,
            panModeBtn,
            panConfigBtn;
    FocusMotion.SpringHandle groupScopeSpring,
            exactMatchSpring,
            vodModeSpring,
            panModeSpring,
            panConfigSpring;
    int activeSearchMode = PanSearchHub.MODE_SUBSCRIPTION;
    boolean showingTvLiveSuggestions;
    FocusMotion.SpringHandle tvInputCapsuleSpring;
    float tvSearchGlyphFocusProgress;
    LinearLayout tvStateContainer, tvRecentContainer, tvFooterRow;
    TvScrollView tvRecentScroll;
    RecyclerView tvResultRecycler;
    GridLayoutManager tvResultLayout;
    TvSearchPosterAdapter tvResultAdapter;
    int shownLimit = 24, renderPasses;
    int searchArtworkScope;
    boolean focusNewResults, restoringResults, cacheDirty, globalBudgetCapped;
    boolean pendingPaginationFocus, deferredRerankPending;
    int pendingPaginationTargetIndex = -1;
    String pendingPaginationAnchorKey = "";
    Set<String> pendingPaginationPrevKeys = Collections.emptySet();
    long lastCacheSnapshotMs, searchStartedMs, totalRenderUiMs, maxRenderUiMs;
    int peakRetainedVideos, peakInFlightImages, searchSourceArrivals;
    ScrollView resultScroll;
    int savedResultScroll;
    int savedRecyclerPos, savedRecyclerOffset;
    long resultTime;
    Cms.Config resultConfig;
    final LinkedHashMap<String, SourceResult> results = new LinkedHashMap<>();
    final Map<String, LinearLayout> posterCards = new HashMap<>();
    final Map<PinyinKeyboardModel.Mode, Button> modeButtons = new LinkedHashMap<>();
    final Map<PinyinKeyboardModel.Mode, GradientDrawable> modeButtonBgs = new LinkedHashMap<>();
    final Map<PinyinKeyboardModel.Mode, FocusMotion.SpringHandle> modeButtonSprings =
            new HashMap<>();
    SearchInputServer qrServer;
    int qrGeneration;
    String qrAddress = "";
    AppDialog qrDialog;
    FrameLayout retainedRoot;
    LinearLayout retainedBody;
    int tvLeftInnerWidthPx;
    int tvResultColumnWidthPx;
    int tvCardPosterWidthPx;
    int tvCardPosterHeightPx;

    static Snapshot cache;

    static final class Snapshot {
        final TvSearchContext context;
        final String query, typedQuery, predictedFor, predictedTitle, filter, searchGroup;
        final long time, multiSourceRev;
        final List<Cms.Site> sites;
        final Map<String, SourceResult> results;
        final Map<String, Integer> scroll, limits, scrollPos, scrollOffset;
        final Map<String, String> focus;
        final PinyinKeyboardModel.Snapshot keyboard;
        final TvSearchImeState ime;
        final int candidatePage, excludedByCheck;
        final boolean leftCollapsed, userMovedRightPaneFocus, exactMatch;
        final String lastLeftFocusTag;

        Snapshot(GlobalSearchScreen screen) {
            context = screen.pageContext;
            query = screen.submitted;
            typedQuery = screen.keyboard == null ? "" : screen.keyboard.query().trim();
            predictedFor = screen.predictedFor == null ? "" : screen.predictedFor;
            predictedTitle = screen.predictedTitle == null ? "" : screen.predictedTitle;
            filter = screen.activeFilter;
            searchGroup = screen.activeSearchGroup == null ? "" : screen.activeSearchGroup;
            time = screen.resultTime;
            multiSourceRev = screen.searchMultiSourceRev;
            sites = new ArrayList<>(screen.searchSites);
            excludedByCheck = screen.excludedBySourceCheck;
            results = new LinkedHashMap<>(screen.results);
            scroll = new HashMap<>(screen.sourceScroll);
            limits = new HashMap<>(screen.sourceLimits);
            scrollPos = new HashMap<>(screen.sourceScrollPos);
            scrollOffset = new HashMap<>(screen.sourceScrollOffset);
            focus = new HashMap<>(screen.sourceFocus);
            keyboard = screen.keyboard == null ? null : screen.keyboard.snapshot();
            ime = screen.imeDraft.copy();
            candidatePage = screen.candidatePage;
            leftCollapsed = screen.tvLeftCollapsed;
            userMovedRightPaneFocus = screen.userMovedRightPaneFocus;
            exactMatch = screen.isExactSearchEnabled();
            lastLeftFocusTag =
                    screen.lastLeftFocusTag == null ? "primary" : screen.lastLeftFocusTag;
        }
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    static boolean matchesRestoredQuery(
            String submittedQuery, String typedQuery, String predictedFor, String predictedTitle) {
        String sub = safeTrim(submittedQuery);
        if (sub.isEmpty()) return false;
        String typed = safeTrim(typedQuery);
        if (sub.equals(typed)) return true;
        String pFor = safeTrim(predictedFor);
        String pTitle = safeTrim(predictedTitle);
        return !typed.isEmpty() && typed.equals(pFor) && (pTitle.isEmpty() || sub.equals(pTitle));
    }

    static boolean shouldReuseSearchState(
            boolean hasStoredSearch,
            String submittedQuery,
            String typedQuery,
            String predictedFor,
            String predictedTitle,
            boolean resuming,
            boolean configMatches,
            boolean privateMatches,
            boolean multiSourceMatches,
            long ageMs) {
        if (!hasStoredSearch
                || safeTrim(submittedQuery).isEmpty()
                || !configMatches
                || !privateMatches
                || !multiSourceMatches
                || ageMs < 0L
                || ageMs >= 7200000L) {
            return false;
        }
        return resuming
                || matchesRestoredQuery(submittedQuery, typedQuery, predictedFor, predictedTitle);
    }

    static boolean shouldCacheSearchSnapshot(
            boolean contextMatches,
            boolean privateMode,
            String submittedQuery,
            int resultCount,
            int siteCount,
            int finishedCount,
            int matchedCount,
            int busyCount) {
        if (!contextMatches || privateMode || safeTrim(submittedQuery).isEmpty()) return false;
        if (resultCount <= 0 && siteCount <= 0) return false;
        return !(siteCount > 0 && finishedCount >= siteCount && matchedCount == 0 && busyCount > 0);
    }

    static String formatEmptyCandidateHint(String composition, boolean hasTitleSuggestions) {
        if (composition == null || composition.isEmpty()) return "";
        return hasTitleSuggestions ? "无单字拼音 · 已联想片名" : "无匹配字 · 可直接搜索";
    }

    boolean hasPendingRestoredResultFocus() {
        return pendingRestoredResultFocus && current();
    }

    static final class SourceResult {
        final Cms.Site site;
        final List<Cms.Video> videos;
        final SearchCoordinator.Outcome outcome;
        final TvSearchPages pages;

        SourceResult(Cms.Site site, List<Cms.Video> videos, SearchCoordinator.Outcome outcome) {
            this(site, videos, outcome, null);
        }

        SourceResult(
                Cms.Site site,
                List<Cms.Video> videos,
                SearchCoordinator.Outcome outcome,
                TvSearchPages pages) {
            this.site = site;
            this.videos = videos;
            this.outcome = outcome;
            this.pages = pages;
        }
    }

    private Cms.Site scopedSingleSite;

    public GlobalSearchScreen(MainActivity activity, String initialKeyword) {
        this(activity, initialKeyword, null);
    }

    public GlobalSearchScreen(MainActivity activity, String initialKeyword, Cms.Site singleSite) {
        a = activity;
        initial = initialKeyword == null ? "" : initialKeyword;
        scopedSingleSite = singleSite;
    }

    /**
     * Responsive column count for Apple TV search poster wall (wider screens 4–5 cols, 720p/1.3x
     * fewer cols).
     */
    static int computeTvSearchColumns(float rightWidthDp, float fontScale) {
        float scaleFactor = fontScale > 1.15f ? 1.22f : 1f;
        float effective = rightWidthDp / scaleFactor;
        if (effective >= 860f) return 6;
        if (effective >= 708f) return 5;
        if (effective >= 520f) return 4;
        if (effective >= 360f) return 3;
        return 2;
    }

    /**
     * Pure-Java adaptive layout metrics for the TV search left keyboard dock. Keeps the reserved
     * suggestion + pinyin zone height invariant across empty / composing / suggestion states so the
     * keyboard below has strictly 0px vertical jitter, while gracefully scaling down for compact
     * viewports (720p, 120% TV scale, and 1.3x fontScale).
     */
    static final class TvLeftKeyboardMetrics {
        final int outerHPadDp;
        final float contentWidthDp;
        final int leftWidthDp;
        final int splitGapDp;
        final int leftPadHDp;
        final int leftPadVDp;
        final int inputRowHDp;
        final int inputGapDp;
        final int suggestSlotHDp;
        final int reservedInnerGapDp;
        final int pinyinSlotHDp;
        final int reservedSuggestZoneHDp;
        final int reservedZoneGapDp;
        final int kbdModeRowHDp;
        final int kbdModeGapDp;
        final int keyRows;
        final int keyHeightDp;
        final int keyMarginHDp;
        final int keyMarginVDp;
        final int cmdTopGapDp;
        final int cmdBtnHDp;
        final int cmdGapHDp;

        TvLeftKeyboardMetrics(
                int outerHPadDp,
                float contentWidthDp,
                int leftWidthDp,
                int splitGapDp,
                int leftPadHDp,
                int leftPadVDp,
                int inputRowHDp,
                int inputGapDp,
                int suggestSlotHDp,
                int reservedInnerGapDp,
                int pinyinSlotHDp,
                int reservedZoneGapDp,
                int kbdModeRowHDp,
                int kbdModeGapDp,
                int keyRows,
                int keyHeightDp,
                int keyMarginHDp,
                int keyMarginVDp,
                int cmdTopGapDp,
                int cmdBtnHDp,
                int cmdGapHDp) {
            this.outerHPadDp = outerHPadDp;
            this.contentWidthDp = contentWidthDp;
            this.leftWidthDp = leftWidthDp;
            this.splitGapDp = splitGapDp;
            this.leftPadHDp = leftPadHDp;
            this.leftPadVDp = leftPadVDp;
            this.inputRowHDp = inputRowHDp;
            this.inputGapDp = inputGapDp;
            this.suggestSlotHDp = suggestSlotHDp;
            this.reservedInnerGapDp = reservedInnerGapDp;
            this.pinyinSlotHDp = pinyinSlotHDp;
            this.reservedSuggestZoneHDp = suggestSlotHDp + reservedInnerGapDp + pinyinSlotHDp;
            this.reservedZoneGapDp = reservedZoneGapDp;
            this.kbdModeRowHDp = kbdModeRowHDp;
            this.kbdModeGapDp = kbdModeGapDp;
            this.keyRows = keyRows;
            this.keyHeightDp = keyHeightDp;
            this.keyMarginHDp = keyMarginHDp;
            this.keyMarginVDp = keyMarginVDp;
            this.cmdTopGapDp = cmdTopGapDp;
            this.cmdBtnHDp = cmdBtnHDp;
            this.cmdGapHDp = cmdGapHDp;
        }

        int keyboardTopOffsetDp() {
            return leftPadVDp
                    + inputRowHDp
                    + inputGapDp
                    + reservedSuggestZoneHDp
                    + reservedZoneGapDp;
        }

        int totalHeightDp() {
            return keyboardTopOffsetDp()
                    + kbdModeRowHDp
                    + kbdModeGapDp
                    + keyRows * (keyHeightDp + keyMarginVDp * 2)
                    + cmdTopGapDp
                    + cmdBtnHDp
                    + leftPadVDp;
        }
    }

    static TvLeftKeyboardMetrics computeTvLeftKeyboardMetrics(
            float windowWidthDp, float windowHeightDp, float fontScale, int splitHeightDp) {
        float safeWinW = Math.max(640f, windowWidthDp);
        float safeWinH = Math.max(360f, windowHeightDp);
        float safeFont = Math.max(0.85f, fontScale);
        int outerHPadDp = safeWinW < 780f ? 18 : 26;
        float contentWidthDp = Math.max(600f, safeWinW - outerHPadDp * 2f);
        int leftWidthDp = Math.max(268, Math.min(314, Math.round(contentWidthDp * 0.34f)));
        int splitGapDp = safeWinW < 780f ? 14 : 22;

        int leftPadHDp = safeWinW < 780f ? 10 : 12;
        int leftPadVDp = 8;
        int inputRowHDp = 40;
        int inputGapDp = 8;
        int suggestSlotHDp = 36;
        int reservedInnerGapDp = 6;
        int pinyinSlotHDp = 32;
        int reservedZoneGapDp = 10;
        int kbdModeRowHDp = 30;
        int kbdModeGapDp = 8;
        int keyRows = 5;
        int keyHeightDp = 34;
        int keyMarginHDp = 3;
        int keyMarginVDp = 3;
        int cmdTopGapDp = 10;
        int cmdBtnHDp = 36;
        int cmdGapHDp = 6;

        int defaultSplit =
                Math.max(
                        300,
                        Math.round(safeWinH - ((safeFont > 1.15f || safeWinH < 470f) ? 50f : 58f)));
        int budgetDp = splitHeightDp > 0 ? Math.max(300, splitHeightDp) : defaultSplit;

        int total =
                leftPadVDp * 2
                        + inputRowHDp
                        + inputGapDp
                        + suggestSlotHDp
                        + reservedInnerGapDp
                        + pinyinSlotHDp
                        + reservedZoneGapDp
                        + kbdModeRowHDp
                        + kbdModeGapDp
                        + keyRows * (keyHeightDp + keyMarginVDp * 2)
                        + cmdTopGapDp
                        + cmdBtnHDp;

        // Tier 1 (476 -> 450dp): soft spacing trim; preserves full 74dp reserved zone, 33dp keys,
        // 6dp key gaps, and 36dp command row.
        while (total > budgetDp) {
            boolean shrunk = false;
            if (reservedZoneGapDp > 6 && total > budgetDp) {
                reservedZoneGapDp--;
                total--;
                shrunk = true;
            }
            if (cmdTopGapDp > 6 && total > budgetDp) {
                cmdTopGapDp--;
                total--;
                shrunk = true;
            }
            if (inputGapDp > 5 && total > budgetDp) {
                inputGapDp--;
                total--;
                shrunk = true;
            }
            if (kbdModeGapDp > 5 && total > budgetDp) {
                kbdModeGapDp--;
                total--;
                shrunk = true;
            }
            if (leftPadVDp > 6 && total - 1 >= budgetDp) {
                leftPadVDp--;
                total -= 2;
                shrunk = true;
            }
            if (!shrunk) break;
        }
        if (total > budgetDp && leftPadVDp > 6) {
            leftPadVDp--;
            total -= 2;
        }
        if (total > budgetDp && keyHeightDp > 33) {
            keyHeightDp--;
            total -= keyRows;
        }

        // Tier 2 (450 -> 416dp): proportional row height trim for 720p viewports while retaining
        // 6dp vertical/horizontal key gaps.
        while (total > budgetDp) {
            boolean shrunk = false;
            if (inputRowHDp > 36 && total > budgetDp) {
                inputRowHDp--;
                total--;
                shrunk = true;
            }
            if (suggestSlotHDp > 32 && total > budgetDp) {
                suggestSlotHDp--;
                total--;
                shrunk = true;
            }
            if (pinyinSlotHDp > 28 && total > budgetDp) {
                pinyinSlotHDp--;
                total--;
                shrunk = true;
            }
            if (reservedInnerGapDp > 4 && total > budgetDp) {
                reservedInnerGapDp--;
                total--;
                shrunk = true;
            }
            if (kbdModeRowHDp > 28 && total > budgetDp) {
                kbdModeRowHDp--;
                total--;
                shrunk = true;
            }
            if (cmdBtnHDp > 32 && total > budgetDp) {
                cmdBtnHDp--;
                total--;
                shrunk = true;
            }
            if (keyHeightDp > 31 && total > budgetDp) {
                keyHeightDp--;
                total -= keyRows;
                shrunk = true;
            }
            if (!shrunk) break;
        }

        // Tier 3 (416 -> 378dp): compact 120% TV UI scale (800x450dp) trim.
        if (total > budgetDp && keyMarginVDp > 2) {
            keyMarginVDp--;
            total -= keyRows * 2;
        }
        while (total > budgetDp) {
            boolean shrunk = false;
            if (reservedZoneGapDp > 4 && total > budgetDp) {
                reservedZoneGapDp--;
                total--;
                shrunk = true;
            }
            if (cmdTopGapDp > 4 && total > budgetDp) {
                cmdTopGapDp--;
                total--;
                shrunk = true;
            }
            if (inputGapDp > 4 && total > budgetDp) {
                inputGapDp--;
                total--;
                shrunk = true;
            }
            if (kbdModeGapDp > 4 && total > budgetDp) {
                kbdModeGapDp--;
                total--;
                shrunk = true;
            }
            if (suggestSlotHDp > 29 && total > budgetDp) {
                suggestSlotHDp--;
                total--;
                shrunk = true;
            }
            if (pinyinSlotHDp > 26 && total > budgetDp) {
                pinyinSlotHDp--;
                total--;
                shrunk = true;
            }
            if (kbdModeRowHDp > 27 && total > budgetDp) {
                kbdModeRowHDp--;
                total--;
                shrunk = true;
            }
            if (keyHeightDp > 28 && total > budgetDp) {
                keyHeightDp--;
                total -= keyRows;
                shrunk = true;
            }
            if (!shrunk) break;
        }

        // Tier 4 (378 -> 300dp): safety floor for ultra-short windows so cmdRow never clips.
        while (total > budgetDp) {
            boolean shrunk = false;
            if (leftPadVDp > 4 && total > budgetDp) {
                leftPadVDp--;
                total -= 2;
                shrunk = true;
            }
            if (inputRowHDp > 32 && total > budgetDp) {
                inputRowHDp--;
                total--;
                shrunk = true;
            }
            if (suggestSlotHDp > 26 && total > budgetDp) {
                suggestSlotHDp--;
                total--;
                shrunk = true;
            }
            if (pinyinSlotHDp > 24 && total > budgetDp) {
                pinyinSlotHDp--;
                total--;
                shrunk = true;
            }
            if (reservedInnerGapDp > 2 && total > budgetDp) {
                reservedInnerGapDp--;
                total--;
                shrunk = true;
            }
            if (reservedZoneGapDp > 2 && total > budgetDp) {
                reservedZoneGapDp--;
                total--;
                shrunk = true;
            }
            if (cmdTopGapDp > 2 && total > budgetDp) {
                cmdTopGapDp--;
                total--;
                shrunk = true;
            }
            if (inputGapDp > 2 && total > budgetDp) {
                inputGapDp--;
                total--;
                shrunk = true;
            }
            if (kbdModeGapDp > 2 && total > budgetDp) {
                kbdModeGapDp--;
                total--;
                shrunk = true;
            }
            if (kbdModeRowHDp > 24 && total > budgetDp) {
                kbdModeRowHDp--;
                total--;
                shrunk = true;
            }
            if (cmdBtnHDp > 28 && total > budgetDp) {
                cmdBtnHDp--;
                total--;
                shrunk = true;
            }
            if (keyHeightDp > 24 && total > budgetDp) {
                keyHeightDp--;
                total -= keyRows;
                shrunk = true;
            }
            if (keyMarginVDp > 1 && total > budgetDp) {
                keyMarginVDp--;
                total -= keyRows * 2;
                shrunk = true;
            }
            if (keyHeightDp > 20 && total > budgetDp) {
                keyHeightDp--;
                total -= keyRows;
                shrunk = true;
            }
            if (!shrunk) break;
        }

        return new TvLeftKeyboardMetrics(
                outerHPadDp,
                contentWidthDp,
                leftWidthDp,
                splitGapDp,
                leftPadHDp,
                leftPadVDp,
                inputRowHDp,
                inputGapDp,
                suggestSlotHDp,
                reservedInnerGapDp,
                pinyinSlotHDp,
                reservedZoneGapDp,
                kbdModeRowHDp,
                kbdModeGapDp,
                keyRows,
                keyHeightDp,
                keyMarginHDp,
                keyMarginVDp,
                cmdTopGapDp,
                cmdBtnHDp,
                cmdGapHDp);
    }

    /**
     * Pre-warms shared pinyin TSV dictionary off the UI thread so first Search open avoids asset
     * I/O.
     */
    static void prewarmDictionaryAsync(final MainActivity a) {
        if (a == null || a.worker == null || PinyinKeyboardModel.hasWarmSharedDictionary()) return;
        a.worker.execute(
                () -> {
                    try {
                        if (!PinyinKeyboardModel.hasWarmSharedDictionary()) {
                            PinyinKeyboardModel.warmSharedDictionary(
                                    a.getAssets().open("search/pinyin-characters.tsv"));
                        }
                    } catch (Throwable ignored) {
                    }
                });
    }

    boolean handleBackPressed() {
        if (closed) return false;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
            qrDialog = null;
            return true;
        }
        if (TvQrInputHelper.isActive()) {
            TvQrInputHelper.dismissActive();
            return true;
        }
        if (imeActive && input != null) {
            finishSystemIme(false);
            hideSystemIme();
            input.setCursorVisible(false);
            input.setShowSoftInputOnFocus(false);
            return true;
        }
        return false;
    }

    boolean handleMenuKey(KeyEvent event) {
        if (!current() || !a.isTvDevice() || event == null) return false;
        if (event.getKeyCode() != KeyEvent.KEYCODE_MENU) return false;
        if (MainActivity.isMenuShortPress(
                event.getAction(), event.isCanceled(), event.getFlags())) {
            if (tvLeftCollapsed) {
                expandLeftPanel(true);
            } else if (!submitted.isEmpty()
                    || (tvRecentContainer != null
                            && tvRecentContainer.getVisibility() == View.VISIBLE
                            && findFirstFocusable(tvRecentContainer) != null)) {
                focusRightPaneForSearch();
            } else if (input != null && input.isShown()) {
                input.requestFocus();
            }
        }
        return true;
    }

    /**
     * Fast TV resume path when returning via BACK from Detail: unhides the retained search tree
     * directly in {@code tvStage} instead of re-inflating keyboard/result views, restoring the
     * source filter, scroll offset, and exact {@code siteKey:vodId} card focus.
     */
    boolean resumeSyncNeeded = false;

    boolean resumeResultsSyncNeeded = false;

    boolean hasUnrenderedResults() {
        if (results.isEmpty()) return false;
        List<TvSearchMatcher.Hit> ranked = collectCurrentRankedHits();
        int cap = Math.min(shownLimit, ranked.size());
        for (int i = 0; i < cap; i++) {
            if (!displayed.contains(ranked.get(i).stableKey())) return true;
        }
        return false;
    }

    public void resumeOrShow() {
        final boolean resuming = shownOnce;
        if (a.isTvDevice()
                && retainedRoot != null
                && retainedBody != null
                && a.tvStage != null
                && retainedRoot.getParent() == a.tvStage
                && pageContext != null
                && contextMatches()
                && keyboard != null) {
            a.preparePage(false);
            if (retainedRoot == null || retainedBody == null) {
                show(resuming);
                return;
            }
            a.searchScreen = this;
            closed = false;
            shownOnce = true;
            pendingRestoredResultFocus = false;
            pageTicket = a.generation;
            a.root = retainedRoot;
            a.body = retainedBody;
            a.scroll = null;
            a.homeDock = null;
            a.homeAmbient = null;
            a.presentRoot(retainedRoot, true);
            a.watchRootLayout(retainedRoot);
            hideCollapseReminderBubble(false);
            updateResultHeader();
            syncTvPinyinBarVisibility();
            updateTitleSuggestions(true);
            boolean needCards = resumeResultsSyncNeeded || hasUnrenderedResults();
            boolean needSync = resumeSyncNeeded || needCards;
            resumeSyncNeeded = false;
            resumeResultsSyncNeeded = false;
            if (sourceCount > 0) {
                updateStatus(sourceCount);
            }
            if (needSync) {
                renderFilters();
                if (needCards) {
                    renderResults();
                }
            } else {
                syncFilterBarVisibility();
            }
            final String targetTag = resolveResumeFocusTag();
            if (tvResultRecycler != null && tvResultLayout != null) {
                final int pos = savedRecyclerPos;
                final int off = savedRecyclerOffset;
                if (pos >= 0 && tvResultAdapter != null && pos < tvResultAdapter.getItemCount()) {
                    tvResultLayout.scrollToPositionWithOffset(pos, off);
                }
                if (targetTag != null && !targetTag.isEmpty()) {
                    View immediate =
                            retainedRoot != null ? retainedRoot.findViewWithTag(targetTag) : null;
                    if (immediate != null && immediate.isShown() && immediate.isFocusable()) {
                        a.tvInitialFocus = immediate;
                    } else {
                        int idx =
                                tvResultAdapter != null
                                        ? tvResultAdapter.indexOfTag(targetTag)
                                        : -1;
                        if (idx >= 0) {
                            focusRestoredCard(idx, pos, off);
                        } else {
                            final int serial = searchSerial;
                            pendingRestoredResultFocus = true;
                            tvResultRecycler.post(
                                    () -> {
                                        pendingRestoredResultFocus = false;
                                        if (!current()
                                                || serial != searchSerial
                                                || retainedRoot == null) return;
                                        View delayed = retainedRoot.findViewWithTag(targetTag);
                                        if (delayed != null
                                                && delayed.isShown()
                                                && delayed.isFocusable()) {
                                            delayed.requestFocus();
                                        }
                                    });
                        }
                    }
                }
            } else {
                if (targetTag != null && !targetTag.isEmpty() && retainedRoot != null) {
                    View v = retainedRoot.findViewWithTag(targetTag);
                    if (v != null && v.isShown() && v.isFocusable()) {
                        a.tvInitialFocus = v;
                    }
                }
                if (resultScroll != null && savedResultScroll > 0) {
                    final int restoreScrollY = savedResultScroll;
                    final int serial = searchSerial;
                    resultScroll.post(
                            () -> {
                                if (current() && serial == searchSerial && resultScroll != null) {
                                    resultScroll.scrollTo(0, restoreScrollY);
                                }
                            });
                }
            }
            if (a.tvInitialFocus == null && !pendingRestoredResultFocus) {
                if (tvLeftCollapsed) {
                    Button tab = filterButtons.get(activeFilter);
                    if (tab == null) tab = filterButtons.get("");
                    if (tab != null && tab.isShown()) {
                        a.tvInitialFocus = tab;
                    }
                } else if (input != null) {
                    a.tvInitialFocus = input;
                }
            }
            resumePendingSources();
            return;
        }
        retainedRoot = null;
        retainedBody = null;
        show(resuming);
    }

    private String resolveResumeFocusTag() {
        String targetTag = sourceFocus.get(activeFilter);
        if ((targetTag == null || targetTag.isEmpty()) && a.current != null) {
            targetTag = a.current.focus;
        }
        return targetTag;
    }

    public void show() {
        show(shownOnce);
    }

    private void show(boolean resuming) {
        if (splitMotion != null) finishPaneMotion();
        if (pageContext != null && !contextMatches()) discardContext();
        PinyinKeyboardModel.Snapshot restoredKeyboard =
                keyboard == null ? null : keyboard.snapshot();
        int restoredCandidatePage = candidatePage;
        String restored = keyboard == null ? (contextDiscarded ? "" : initial) : keyboard.query();
        boolean priorLeftCollapsed = tvLeftCollapsed;
        boolean priorUserMovedRight = userMovedRightPaneFocus;
        String priorLastLeftFocus = lastLeftFocusTag;
        String priorPredictedFor = predictedFor;
        String priorPredictedTitle = predictedTitle;
        String priorSearchGroup = activeSearchGroup;
        long currentMultiRev = a.multiSourceRevision();
        long nowMs = System.currentTimeMillis();
        Snapshot saved = cache;
        boolean instanceHasStored = !results.isEmpty() || !searchSites.isEmpty();
        String persistedGroupScope =
                scopedSingleSite == null ? TvSearchGroupStore.activeScope(a) : "";
        if (persistedGroupScope == null) persistedGroupScope = "";
        if (scopedSingleSite == null
                && !Objects.equals(
                        priorSearchGroup == null ? "" : priorSearchGroup, persistedGroupScope)) {
            instanceHasStored = false;
        }
        if (saved != null
                && scopedSingleSite == null
                && !Objects.equals(
                        saved.searchGroup == null ? "" : saved.searchGroup, persistedGroupScope)) {
            saved = null;
        }
        if (!instanceHasStored
                && saved != null
                && saved.context != null
                && saved.exactMatch == isExactSearchEnabled()
                && !a.privateMode
                && shouldReuseSearchState(
                        !saved.results.isEmpty() || !saved.sites.isEmpty(),
                        saved.query,
                        restored,
                        saved.predictedFor,
                        saved.predictedTitle,
                        resuming,
                        saved.context.matches(a.config, a.privateMode, a.engineEpoch),
                        !a.privateMode,
                        saved.multiSourceRev == 0L || saved.multiSourceRev == currentMultiRev,
                        nowMs - saved.time)) {
            submitted = saved.query;
            restored = saved.typedQuery.isEmpty() ? saved.query : saved.typedQuery;
            restoredKeyboard = saved.keyboard;
            imeDraft = saved.ime.copy();
            restoredCandidatePage = saved.candidatePage;
            priorLeftCollapsed = saved.leftCollapsed;
            priorUserMovedRight = saved.userMovedRightPaneFocus;
            priorLastLeftFocus = saved.lastLeftFocusTag;
            priorPredictedFor = saved.predictedFor;
            priorPredictedTitle = saved.predictedTitle;
            priorSearchGroup = saved.searchGroup;
            searchMultiSourceRev = saved.multiSourceRev;
            resultConfig = a.config;
            resultPrivateMode = a.privateMode;
            resultTime = saved.time;
            results.putAll(saved.results);
            searchSites.addAll(saved.sites);
            excludedBySourceCheck = saved.excludedByCheck;
            sourceCount = searchSites.size();
            activeFilter = saved.filter;
            sourceScroll.putAll(saved.scroll);
            sourceLimits.putAll(saved.limits);
            sourceScrollPos.putAll(saved.scrollPos);
            sourceScrollOffset.putAll(saved.scrollOffset);
            sourceFocus.putAll(saved.focus);
            shownLimit =
                    sourceLimits.containsKey(activeFilter) ? sourceLimits.get(activeFilter) : 24;
            savedResultScroll =
                    sourceScroll.containsKey(activeFilter) ? sourceScroll.get(activeFilter) : 0;
            savedRecyclerPos =
                    sourceScrollPos.containsKey(activeFilter)
                            ? sourceScrollPos.get(activeFilter)
                            : 0;
            savedRecyclerOffset =
                    sourceScrollOffset.containsKey(activeFilter)
                            ? sourceScrollOffset.get(activeFilter)
                            : 0;
            recount();
            instanceHasStored = true;
        }
        boolean searchAgain =
                !submitted.isEmpty() || (!contextDiscarded && !initial.trim().isEmpty());
        boolean reuse =
                shouldReuseSearchState(
                        instanceHasStored,
                        submitted,
                        restored,
                        priorPredictedFor,
                        priorPredictedTitle,
                        resuming,
                        resultConfig == a.config,
                        resultPrivateMode == a.privateMode,
                        searchMultiSourceRev == 0L || searchMultiSourceRev == currentMultiRev,
                        nowMs - resultTime);
        if (reuse) {
            shownLimit =
                    sourceLimits.containsKey(activeFilter)
                            ? sourceLimits.get(activeFilter)
                            : shownLimit;
            savedResultScroll =
                    sourceScroll.containsKey(activeFilter)
                            ? sourceScroll.get(activeFilter)
                            : savedResultScroll;
            savedRecyclerPos =
                    sourceScrollPos.containsKey(activeFilter)
                            ? sourceScrollPos.get(activeFilter)
                            : savedRecyclerPos;
            savedRecyclerOffset =
                    sourceScrollOffset.containsKey(activeFilter)
                            ? sourceScrollOffset.get(activeFilter)
                            : savedRecyclerOffset;
        }
        if (a.isTvDevice()) {
            a.renderDirectTvPage();
        } else {
            a.renderPage("", "");
        }
        retainedRoot = a.isTvDevice() ? a.root : null;
        retainedBody = a.isTvDevice() ? a.body : null;
        closed = false;
        shownOnce = true;
        pendingRestoredResultFocus = false;
        hasTitleSuggestionsMatched = false;
        edited = "";
        syncingInput = false;
        imeActive = false;
        lastInputClickMs = 0L;
        lastLeftFocusTag = reuse && priorLastLeftFocus != null ? priorLastLeftFocus : "primary";
        userMovedRightPaneFocus = reuse && priorUserMovedRight;
        predictedFor = reuse && priorPredictedFor != null ? priorPredictedFor : "";
        predictedTitle = reuse && priorPredictedTitle != null ? priorPredictedTitle : "";
        if (scopedSingleSite == null) {
            activeSearchGroup = persistedGroupScope;
        } else if (reuse && priorSearchGroup != null) {
            activeSearchGroup = priorSearchGroup;
        }
        suggestedQuery = null;
        if (pendingInputClick != null) {
            a.ui.removeCallbacks(pendingInputClick);
            pendingInputClick = null;
        }
        filterButtons.clear();
        filterBgs.clear();
        filterSprings.clear();
        filterNames.clear();
        renderedFilterLabels.clear();
        renderedFilterStates.clear();
        displayed.clear();
        displayedItems.clear();
        clearCards();
        modeButtons.clear();
        modeButtonBgs.clear();
        modeButtonSprings.clear();
        globalBudgetCapped = false;
        cacheDirty = false;
        resultGrid = null;
        lastRow = null;
        emptyResult = null;
        moreResults = null;
        retryAllBtn = null;
        groupScopeBtn = null;
        groupScopeSpring = null;
        tvResultRecycler = null;
        tvResultLayout = null;
        tvResultAdapter = null;
        tvStateContainer = null;
        tvRecentContainer = null;
        tvRecentScroll = null;
        tvFooterRow = null;
        tvHeaderTitle = null;
        tvHeaderMeta = null;
        tvTopHint = null;
        tvLeftPanel = null;
        tvRightPanel = null;
        tvInputCapsule = null;
        tvInputCapsuleBg = null;
        tvInputCapsuleSpring = null;
        tvSearchGlyphFocusProgress = 0f;
        tvSearchGlyph = null;
        tvVoiceIconBtn = null;
        tvQrIconBtn = null;
        hideCollapseReminderBubble(false);
        tvCollapseBubble = null;
        tvLeftCollapsed = reuse && priorLeftCollapsed;
        tvLeftSuggestionScroll = null;
        tvLeftSuggestions = null;
        tvReservedSuggestZone = null;
        tvPinyinSlot = null;
        tvPinyinIdleHint = null;
        tvCompositionBadgeBg = null;
        tvLeftMetrics = null;
        filterScrollView = null;
        sourcePicker = null;
        pinnedSource = "";
        pageTicket = a.generation;
        if (!reuse) {
            searchMultiSourceRev = 0L;
        }
        pageContext = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        // Solid opaque BG_PAGE avoids 1920x1080 full-screen GradientDrawable shader overdraw on
        // Mali-450 during RecyclerView scroll frames and matches TvSearchPosterArtView corner
        // masks.
        a.root.setBackgroundColor(BG_PAGE);
        if (!a.isTvDevice()) {
            if (a.root.getChildAt(0) instanceof ImageLoader.Atmosphere) a.root.removeViewAt(0);
        }
        try {
            if (!PinyinKeyboardModel.hasWarmSharedDictionary()) {
                PinyinKeyboardModel.warmSharedDictionary(
                        a.getAssets().open("search/pinyin-characters.tsv"));
            }
            keyboard = PinyinKeyboardModel.fromWarmSharedDictionary();
        } catch (Exception missing) {
            a.paragraph("内置拼音字库无法读取，请重新安装完整版本。");
            return;
        }
        if (restoredKeyboard != null) keyboard.restore(restoredKeyboard);
        else keyboard.set(restored);

        if (a.isTvDevice()) {
            buildTvAppleStyleLayout(reuse, restored, searchAgain, restoredCandidatePage);
        } else {
            buildLegacyLayout(reuse, restored, searchAgain, restoredCandidatePage);
        }
        if (reuse) resumePendingSources();
    }

    static List<Cms.Site> pendingSources(
            List<Cms.Site> sites, Map<String, SourceResult> completed) {
        List<Cms.Site> pending = new ArrayList<>();
        for (Cms.Site site : sites) {
            if (site != null && !completed.containsKey(site.key)) pending.add(site);
        }
        return pending;
    }

    private void resumePendingSources() {
        if (!current() || coordinator != null || submitted.isEmpty() || finished >= sourceCount)
            return;
        List<Cms.Site> pending = new ArrayList<>();
        for (Cms.Site site : pendingSources(searchSites, results)) {
            if (a.isSiteEnabledInMultiSource(site.key)) {
                pending.add(site);
            } else {
                results.put(
                        site.key,
                        new SourceResult(
                                site, Collections.emptyList(), SearchCoordinator.Outcome.BUSY));
            }
        }
        recount();
        if (!pending.isEmpty()) {
            startSources(pending, submitted, searchSerial);
        }
        updateStatus(sourceCount);
    }

    private void buildTvAppleStyleLayout(
            boolean reuse, String restored, boolean searchAgain, int restoredCandidatePage) {
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        float density = Math.max(0.5f, dm.density);
        float scaledDensity = Math.max(density, dm.scaledDensity);
        float fontScale = Math.max(0.85f, a.getResources().getConfiguration().fontScale);
        float windowWidthDp = a.windowWidth() / density;
        float windowHeightDp = a.windowHeight() / density;

        boolean compactHeader = fontScale > 1.15f || windowHeightDp < 470f;
        int outerHPadDp = windowWidthDp < 780f ? 18 : 26;
        int outerTopDp = compactHeader ? 8 : 10;
        int outerBottomDp = compactHeader ? 8 : 10;
        a.body.setPadding(
                a.dp(outerHPadDp), a.dp(outerTopDp), a.dp(outerHPadDp), a.dp(outerBottomDp));
        a.body.setClipChildren(false);
        a.body.setClipToPadding(false);

        // Slim top bar ("搜索" title + private-space tag when active + frosted remote hint pill)
        LinearLayout topBar = a.row();
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView pageTitle = a.text("搜索", 23, TEXT_PRIMARY);
        pageTitle.setTypeface(null, Typeface.BOLD);
        pageTitle.setIncludeFontPadding(false);
        topBar.addView(pageTitle, new LinearLayout.LayoutParams(-2, -2));
        if (a.privateMode) {
            TextView brandSub = a.text(" · 隐私空间", 11.5f, TEXT_MUTED);
            brandSub.setIncludeFontPadding(false);
            LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(-2, -2);
            brandLp.leftMargin = a.dp(8);
            topBar.addView(brandSub, brandLp);
        }
        View spacer = new View(a);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
        tvTopHint = a.text("↑↓←→ 移动  ·  确认选择  ·  返回退出", 10.5f, TEXT_SECONDARY);
        tvTopHint.setIncludeFontPadding(false);
        tvTopHint.setSingleLine(true);
        tvTopHint.setPadding(a.dp(10), a.dp(3), a.dp(10), a.dp(3));
        GradientDrawable hintPillBg = new GradientDrawable();
        hintPillBg.setColor(0x16ffffff);
        hintPillBg.setCornerRadius(a.dp(11));
        tvTopHint.setBackground(hintPillBg);
        topBar.addView(tvTopHint, new LinearLayout.LayoutParams(-2, -2));
        // Derive the header height from the actual Android font metrics, including nonlinear
        // system text scaling. Compact mode trims the gaps, not the title's glyphs.
        topBar.measure(
                View.MeasureSpec.makeMeasureSpec(
                        Math.max(1, a.windowWidth() - a.dp(2 * outerHPadDp)),
                        View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int topBarH = Math.max(a.dp(compactHeader ? 30 : 32), topBar.getMeasuredHeight());
        int topBarGap = a.dp(compactHeader ? 4 : 6);
        LinearLayout.LayoutParams topBarLp = new LinearLayout.LayoutParams(-1, topBarH);
        topBarLp.bottomMargin = topBarGap;
        a.body.addView(topBar, topBarLp);

        int splitHeightPx =
                Math.max(
                        a.dp(300),
                        a.windowHeight() - a.dp(outerTopDp + outerBottomDp) - topBarH - topBarGap);
        int splitHeightDp = Math.max(300, (int) Math.floor(splitHeightPx / density));
        TvLeftKeyboardMetrics leftMetrics =
                computeTvLeftKeyboardMetrics(
                        windowWidthDp, windowHeightDp, fontScale, splitHeightDp);
        tvLeftMetrics = leftMetrics;

        float contentWidthDp = leftMetrics.contentWidthDp;
        int leftWidthDp = leftMetrics.leftWidthDp;
        int splitGapDp = leftMetrics.splitGapDp;
        float rightWidthDp = Math.max(320f, contentWidthDp - leftWidthDp - splitGapDp);

        tvContentWidthDp = contentWidthDp;
        tvFontScale = fontScale;
        tvExpandedLeftWidthDp = leftWidthDp;
        tvExpandedSplitGapDp = splitGapDp;
        tvSplitHeightPx = splitHeightPx;

        columns = computeTvSearchColumns(rightWidthDp, fontScale);
        int rightWidthPx = a.dp(Math.round(rightWidthDp));
        int cellOuterMarginPx = a.dp(8);
        tvCellOuterMarginPx = cellOuterMarginPx;
        tvResultColumnWidthPx = Math.max(a.dp(92), (rightWidthPx - a.dp(8)) / Math.max(1, columns));

        // Reserve FULL 2 title lines + FULL 1 metadata line + focus-ring & chrome heights using
        // real scaledDensity BEFORE deriving 2:3 poster height so Row 1 metadata is 100% visible
        // in normal and focused states across 1080p, simulated 720p, and 1.3x fontScale.
        int filterBarH = a.dp(fontScale > 1.15f ? 42 : 44);
        int filterBarTop = a.dp(fontScale > 1.15f ? 3 : 4);
        int sugBarH = a.dp(fontScale > 1.15f ? 40 : 38);
        int sugBarBottom = a.dp(4);
        int footerBarH = a.dp(fontScale > 1.15f ? 38 : 42);
        int headerLinePx = (int) Math.ceil(21f * scaledDensity * 1.32f) + a.dp(8);
        int statusLinePx = (int) Math.ceil(12f * scaledDensity * 1.35f) + a.dp(6);
        int rvVertPadPx = a.dp(6) + a.dp(12);
        int rightChromePx =
                headerLinePx
                        + filterBarH
                        + filterBarTop
                        + statusLinePx
                        + sugBarH
                        + sugBarBottom
                        + footerBarH
                        + rvVertPadPx;
        int titleTwoLinesPx = (int) Math.ceil(2f * 13.5f * scaledDensity * 1.32f) + a.dp(6);
        int metaOneLinePx = (int) Math.ceil(11.5f * scaledDensity * 1.45f) + a.dp(6);
        int cardChromePx = a.dp(5 + 10 + 9 + 7 + 3 + 12) + titleTwoLinesPx + metaOneLinePx;
        tvRightChromePx = rightChromePx;
        tvCardChromePx = cardChromePx;
        int maxPosterH = Math.max(a.dp(108), splitHeightPx - rightChromePx - cardChromePx);
        int rawPosterW = Math.max(a.dp(76), tvResultColumnWidthPx - cellOuterMarginPx - a.dp(12));
        int cappedPosterW = Math.max(a.dp(72), Math.round(maxPosterH / 1.5f));
        tvCardPosterWidthPx = Math.min(rawPosterW, cappedPosterW);
        tvCardPosterHeightPx = Math.round(tvCardPosterWidthPx * 1.5f);

        FrameLayout split =
                new FrameLayout(a) {
                    @Override
                    public View focusSearch(View focused, int direction) {
                        if (a.isTvDevice() && !tvLeftCollapsed && focused != null) {
                            if (tvLeftPanel != null && isFocusInside(tvLeftPanel, focused)) {
                                // tvRightPanel shares layout x=0 and shifts visually via
                                // translationX, which FocusFinder ignores. Scope focus searches
                                // inside tvLeftPanel so LEFT/UP/DOWN never jump into tvRightPanel.
                                return android.view.FocusFinder.getInstance()
                                        .findNextFocus(tvLeftPanel, focused, direction);
                            }
                            if (tvRightPanel != null && isFocusInside(tvRightPanel, focused)) {
                                View nextInRight =
                                        android.view.FocusFinder.getInstance()
                                                .findNextFocus(tvRightPanel, focused, direction);
                                if (direction == View.FOCUS_LEFT) {
                                    return isSameRowLeftNeighbor(tvRightPanel, focused, nextInRight)
                                            ? nextInRight
                                            : null;
                                }
                                return nextInRight;
                            }
                        }
                        return super.focusSearch(focused, direction);
                    }

                    @Override
                    public boolean dispatchKeyEvent(KeyEvent event) {
                        if (a.isTvDevice()
                                && !tvLeftCollapsed
                                && tvLeftPanel != null
                                && event != null
                                && event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            View focused = findFocus();
                            if (focused != null && isFocusInside(tvLeftPanel, focused)) {
                                boolean imeEditing = imeActive && focused == input;
                                View nextRight =
                                        imeEditing
                                                ? null
                                                : android.view.FocusFinder.getInstance()
                                                        .findNextFocus(
                                                                tvLeftPanel,
                                                                focused,
                                                                View.FOCUS_RIGHT);
                                boolean hasSameRowRight =
                                        isSameRowRightNeighbor(tvLeftPanel, focused, nextRight);
                                if (shouldFocusRightFromLeftPanelBoundary(
                                        true, tvLeftCollapsed, imeEditing, hasSameRowRight)) {
                                    return focusRightFromLeft();
                                }
                                if (hasSameRowRight && nextRight.requestFocus()) {
                                    return true;
                                }
                            }
                        }
                        return super.dispatchKeyEvent(event);
                    }
                };
        split.setClipChildren(true);
        split.setClipToPadding(false);
        a.body.addView(split, new LinearLayout.LayoutParams(-1, splitHeightPx));

        // ---- Left Input Panel (~34% width, collapsible frosted glass dock with zero Y-jitter)
        // ----
        int leftPadHDp = leftMetrics.leftPadHDp;
        int leftPadVDp = leftMetrics.leftPadVDp;
        LinearLayout left = a.vertical();
        left.setPadding(a.dp(leftPadHDp), a.dp(leftPadVDp), a.dp(leftPadHDp), a.dp(leftPadVDp));
        left.setClipChildren(false);
        left.setClipToPadding(false);
        TvScrollView keyboardScroll = new TvScrollView(a);
        keyboardScroll.setFocusFrameEnabled(false);
        keyboardScroll.setTag("search-keyboard-scroll");
        keyboardScroll.setVerticalScrollBarEnabled(false);
        keyboardScroll.setFillViewport(false);
        keyboardScroll.setFocusable(false);
        keyboardScroll.setFocusableInTouchMode(false);
        keyboardScroll.setBackground(TvPageSurface.panel(a));
        keyboardScroll.setClipChildren(true);
        keyboardScroll.setClipToPadding(true);
        keyboardScroll.addView(left, new ScrollView.LayoutParams(-1, -2));
        tvLeftPanel = keyboardScroll;
        leftFocusMode = keyboardScroll.getDescendantFocusability();
        splitProgress = 0f;
        split.addView(
                keyboardScroll,
                new FrameLayout.LayoutParams(
                        a.dp(leftWidthDp),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.LEFT));

        tvLeftInnerWidthPx = Math.max(a.dp(180), a.dp(leftWidthDp - leftPadHDp * 2));

        // 1. Search Input Row: single unified focus capsule [glyph + EditText] + peer QR icon
        int inputRowH = a.dp(leftMetrics.inputRowHDp);
        int qrBtnPx = inputRowH;
        tvInputCapsuleBg = new GradientDrawable();
        tvInputCapsuleBg.setColor(BG_FIELD);
        tvInputCapsuleBg.setCornerRadius(a.dp(10));

        tvInputCapsule = a.row();
        tvInputCapsule.setTag("search-input-capsule");
        tvInputCapsule.setGravity(Gravity.CENTER_VERTICAL);
        tvInputCapsule.setPadding(a.dp(8), 0, a.dp(8), 0);
        tvInputCapsule.setBackground(tvInputCapsuleBg);

        tvSearchGlyph = buildTvSearchGlyph();
        LinearLayout.LayoutParams glyphLp = new LinearLayout.LayoutParams(a.dp(18), a.dp(18));
        glyphLp.rightMargin = a.dp(6);
        tvInputCapsule.addView(tvSearchGlyph, glyphLp);

        input = createSearchEditText(true);
        if (input.getId() == View.NO_ID) input.setId(View.generateViewId());
        tvInputCapsule.addView(input, new LinearLayout.LayoutParams(0, -1, 1f));

        LinearLayout inputRow = a.row();
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setClipChildren(false);
        inputRow.setClipToPadding(false);
        inputRow.addView(tvInputCapsule, new LinearLayout.LayoutParams(0, inputRowH, 1f));

        tvVoiceIconBtn = null;
        if (MainActivity.isVoiceRecognitionAvailable(a)) {
            tvVoiceIconBtn = buildTvVoiceIconButton();
            if (tvVoiceIconBtn.getId() == View.NO_ID) tvVoiceIconBtn.setId(View.generateViewId());
            LinearLayout.LayoutParams voiceLp = new LinearLayout.LayoutParams(qrBtnPx, inputRowH);
            voiceLp.leftMargin = a.dp(6);
            inputRow.addView(tvVoiceIconBtn, voiceLp);
        }

        tvQrIconBtn = buildTvQrIconButton();
        if (tvQrIconBtn.getId() == View.NO_ID) tvQrIconBtn.setId(View.generateViewId());
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(qrBtnPx, inputRowH);
        qrLp.leftMargin = a.dp(6);
        inputRow.addView(tvQrIconBtn, qrLp);

        input.setNextFocusLeftId(input.getId());
        input.setNextFocusUpId(input.getId());
        tvQrIconBtn.setNextFocusUpId(tvQrIconBtn.getId());
        if (tvVoiceIconBtn != null) {
            input.setNextFocusRightId(tvVoiceIconBtn.getId());
            tvVoiceIconBtn.setNextFocusLeftId(input.getId());
            tvVoiceIconBtn.setNextFocusRightId(tvQrIconBtn.getId());
            tvVoiceIconBtn.setNextFocusUpId(tvVoiceIconBtn.getId());
            tvQrIconBtn.setNextFocusLeftId(tvVoiceIconBtn.getId());
        } else {
            input.setNextFocusRightId(tvQrIconBtn.getId());
            tvQrIconBtn.setNextFocusLeftId(input.getId());
        }
        LinearLayout.LayoutParams inputRowLp = new LinearLayout.LayoutParams(-1, inputRowH);
        inputRowLp.bottomMargin = a.dp(leftMetrics.inputGapDp);
        left.addView(inputRow, inputRowLp);

        // 3. Always-Visible Constant-Height Reserved Suggestion + Pinyin Candidate Zone
        // Fixed height guarantees strictly 0px keyboard Y-shift across empty / composing /
        // suggestion states.
        tvReservedSuggestZone = a.vertical();
        tvReservedSuggestZone.setTag("search-reserved-suggest-zone");
        tvReservedSuggestZone.setFocusable(false);
        tvReservedSuggestZone.setFocusableInTouchMode(false);
        tvReservedSuggestZone.setClipChildren(false);
        tvReservedSuggestZone.setClipToPadding(false);
        tvReservedSuggestZone.setVisibility(View.VISIBLE);

        // 3a. Upper Sub-Slot: Quick-completion / live title suggestion capsules (ALWAYS VISIBLE)
        tvLeftSuggestionScroll = new HorizontalScrollView(a);
        tvLeftSuggestionScroll.setTag("search-left-suggestions-scroll");
        tvLeftSuggestionScroll.setHorizontalScrollBarEnabled(false);
        tvLeftSuggestionScroll.setFocusable(false);
        tvLeftSuggestionScroll.setFocusableInTouchMode(false);
        tvLeftSuggestionScroll.setClipChildren(true);
        tvLeftSuggestionScroll.setClipToPadding(true);
        tvLeftSuggestionScroll.setVisibility(View.VISIBLE);
        tvLeftSuggestions = a.row();
        tvLeftSuggestions.setTag("search-left-suggestions");
        tvLeftSuggestions.setGravity(Gravity.CENTER_VERTICAL);
        tvLeftSuggestions.setFocusable(false);
        tvLeftSuggestions.setFocusableInTouchMode(false);
        tvLeftSuggestions.setClipChildren(false);
        tvLeftSuggestions.setClipToPadding(false);
        tvLeftSuggestions.setPadding(a.dp(5), a.dp(3), a.dp(6), a.dp(3));
        tvLeftSuggestionScroll.addView(
                tvLeftSuggestions, new HorizontalScrollView.LayoutParams(-2, -1));
        LinearLayout.LayoutParams leftSugLp =
                new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.suggestSlotHDp));
        leftSugLp.bottomMargin = a.dp(leftMetrics.reservedInnerGapDp);
        tvReservedSuggestZone.addView(tvLeftSuggestionScroll, leftSugLp);

        // 3b. Lower Sub-Slot: Pinyin composition badge + horizontal candidate pills (ALWAYS
        // VISIBLE)
        tvPinyinSlot = new FrameLayout(a);
        tvPinyinSlot.setTag("search-pinyin-slot");
        tvPinyinSlot.setFocusable(false);
        tvPinyinSlot.setFocusableInTouchMode(false);
        tvPinyinSlot.setClipChildren(false);
        tvPinyinSlot.setClipToPadding(false);
        tvPinyinSlot.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2));
        GradientDrawable pinyinSlotBg = new GradientDrawable();
        pinyinSlotBg.setColor(0x5510141c);
        pinyinSlotBg.setStroke(Math.max(1, a.dp(0.8f)), 0x12ffffff);
        pinyinSlotBg.setCornerRadius(a.dp(9));
        tvPinyinSlot.setBackground(pinyinSlotBg);
        tvPinyinSlot.setVisibility(View.VISIBLE);

        tvPinyinIdleHint = a.text("拼音候选词", 10.5f, TEXT_MUTED);
        tvPinyinIdleHint.setTag("search-pinyin-idle-hint");
        tvPinyinIdleHint.setSingleLine(true);
        tvPinyinIdleHint.setEllipsize(TextUtils.TruncateAt.END);
        tvPinyinIdleHint.setIncludeFontPadding(false);
        tvPinyinIdleHint.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        tvPinyinIdleHint.setAlpha(0.36f);
        tvPinyinIdleHint.setFocusable(false);
        tvPinyinIdleHint.setFocusableInTouchMode(false);
        tvPinyinIdleHint.setClickable(false);
        tvPinyinSlot.addView(tvPinyinIdleHint, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout tvPinyinActiveRow = a.row();
        tvPinyinActiveRow.setGravity(Gravity.CENTER_VERTICAL);
        tvPinyinActiveRow.setFocusable(false);
        tvPinyinActiveRow.setFocusableInTouchMode(false);
        tvPinyinActiveRow.setClipChildren(false);
        tvPinyinActiveRow.setClipToPadding(false);

        tvCompositionBadgeBg = new GradientDrawable();
        tvCompositionBadgeBg.setColor(0x24ffffff);
        tvCompositionBadgeBg.setCornerRadius(a.dp(6));

        composition = a.text("", 11f, TEXT_PRIMARY);
        composition.setSingleLine(true);
        composition.setEllipsize(TextUtils.TruncateAt.START);
        composition.setIncludeFontPadding(false);
        composition.setGravity(Gravity.CENTER_VERTICAL);
        composition.setFocusable(false);
        composition.setClickable(false);
        composition.setVisibility(View.GONE);
        LinearLayout.LayoutParams compLp = new LinearLayout.LayoutParams(-2, -2);
        compLp.rightMargin = a.dp(6);
        tvPinyinActiveRow.addView(composition, compLp);

        candidates = a.row();
        candidates.setGravity(Gravity.CENTER_VERTICAL);
        candidates.setFocusable(false);
        candidates.setFocusableInTouchMode(false);
        candidates.setClipChildren(false);
        candidates.setClipToPadding(false);
        candidates.setVisibility(View.GONE);
        tvPinyinActiveRow.addView(candidates, new LinearLayout.LayoutParams(0, -1, 1f));

        tvPinyinSlot.addView(tvPinyinActiveRow, new FrameLayout.LayoutParams(-1, -1));
        tvReservedSuggestZone.addView(
                tvPinyinSlot, new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.pinyinSlotHDp)));

        LinearLayout.LayoutParams reservedZoneLp =
                new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.reservedSuggestZoneHDp));
        reservedZoneLp.bottomMargin = a.dp(leftMetrics.reservedZoneGapDp);
        left.addView(tvReservedSuggestZone, reservedZoneLp);

        // Keyboard type row.
        LinearLayout kbdModeRow = a.row();
        kbdModeRow.setGravity(Gravity.CENTER_VERTICAL);
        kbdModeRow.setClipChildren(false);
        kbdModeRow.setClipToPadding(false);
        TextView kbdLabel = a.text("键盘", 10.5f, TEXT_MUTED);
        kbdLabel.setIncludeFontPadding(false);
        kbdLabel.setSingleLine(true);
        int kbdLabelW = a.dp(fontScale > 1.15f ? 34 : 28);
        kbdModeRow.addView(kbdLabel, new LinearLayout.LayoutParams(kbdLabelW, -2));
        modeButton(kbdModeRow, "拼音", PinyinKeyboardModel.Mode.PINYIN, 0);
        modeButton(kbdModeRow, "字母", PinyinKeyboardModel.Mode.LETTERS, 0);
        modeButton(kbdModeRow, "123", PinyinKeyboardModel.Mode.NUMBERS, 0);
        LinearLayout.LayoutParams kbdModeLp =
                new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.kbdModeRowHDp));
        kbdModeLp.bottomMargin = a.dp(leftMetrics.kbdModeGapDp);
        left.addView(kbdModeRow, kbdModeLp);

        // 5. 6x5 Roomy On-screen Remote Keyboard (pinned cleanly in lower panel)
        keys = a.vertical();
        keys.setClipChildren(false);
        keys.setClipToPadding(false);
        left.addView(keys);

        // 6. Bottom Command Row: [空格 | 退格 | 清空 | 搜索] (Fits 100% cleanly on 720p, 1080p, 120%, 1.3x)
        LinearLayout cmdRow = a.row();
        cmdRow.setGravity(Gravity.CENTER_VERTICAL);
        cmdRow.setClipChildren(false);
        cmdRow.setClipToPadding(false);
        int cmdBtnH = a.dp(leftMetrics.cmdBtnHDp);
        addTvCommandButton(
                cmdRow,
                "空格",
                "search-space",
                false,
                0,
                cmdBtnH,
                () -> {
                    keyboard.space();
                    changed();
                });
        addTvCommandButton(
                cmdRow,
                "退格",
                "search-delete",
                false,
                0,
                cmdBtnH,
                () -> {
                    keyboard.backspace();
                    changed();
                });
        addTvCommandButton(
                cmdRow,
                "清空",
                "search-clear",
                false,
                0,
                cmdBtnH,
                () -> {
                    keyboard.clear();
                    changed();
                });
        addTvCommandButton(cmdRow, "搜索", "search-submit", true, 0, cmdBtnH, () -> submit());
        LinearLayout.LayoutParams cmdRowLp = new LinearLayout.LayoutParams(-1, cmdBtnH);
        cmdRowLp.topMargin = a.dp(leftMetrics.cmdTopGapDp);
        left.addView(cmdRow, cmdRowLp);

        // ---- Right Content Area (~66% width; expands to 100% when left sidebar collapses) ----
        LinearLayout right =
                new LinearLayout(a) {
                    @Override
                    public boolean dispatchKeyEvent(KeyEvent event) {
                        if (super.dispatchKeyEvent(event)) return true;
                        if (a.isTvDevice()
                                && event != null
                                && event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT) {
                            View focused = findFocus();
                            View nextLeft =
                                    focused == null
                                            ? null
                                            : android.view.FocusFinder.getInstance()
                                                    .findNextFocus(this, focused, View.FOCUS_LEFT);
                            boolean noSameRowLeft = !isSameRowLeftNeighbor(this, focused, nextLeft);
                            if (shouldAutoExpandOnLeftBoundary(true, tvLeftCollapsed, noSameRowLeft)
                                    || (!tvLeftCollapsed && noSameRowLeft)) {
                                return restoreLeftFocus();
                            }
                        }
                        return false;
                    }
                };
        right.setOrientation(LinearLayout.VERTICAL);
        right.setTag("search-right-panel");
        right.setClipChildren(true);
        right.setClipToPadding(true);
        tvRightPanel = right;
        split.addView(
                right, new FrameLayout.LayoutParams(rightWidthPx, -1, Gravity.TOP | Gravity.LEFT));
        layoutPaneProgress(0f);
        observePaneFocus(split, keyboardScroll, right);

        // Right Header: Apple TV bold section title + dual search mode switch (订阅源搜索 / 盘搜) +
        // controls
        activeSearchMode =
                scopedSingleSite != null
                        ? PanSearchHub.MODE_SUBSCRIPTION
                        : ((a.config == null || a.config.sites == null || a.config.sites.isEmpty())
                                        && !a.privateMode
                                        && PanSearchHub.totalConfiguredCount(a) > 0
                                ? PanSearchHub.MODE_PAN_SEARCH
                                : PanSearchHub.getSearchMode(a));
        LinearLayout rightHeader = a.row();
        rightHeader.setGravity(Gravity.CENTER_VERTICAL);
        rightHeader.setClipChildren(false);
        rightHeader.setClipToPadding(false);
        rightHeader.setPadding(a.dp(4), a.dp(4), a.dp(6), a.dp(4));
        tvHeaderTitle =
                a.text(
                        activeSearchMode == PanSearchHub.MODE_PAN_SEARCH ? "盘搜" : "探索与搜索",
                        21,
                        TEXT_PRIMARY);
        tvHeaderTitle.setTypeface(null, Typeface.BOLD);
        tvHeaderTitle.setSingleLine(true);
        tvHeaderTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvHeaderTitle.setIncludeFontPadding(false);
        rightHeader.addView(tvHeaderTitle, new LinearLayout.LayoutParams(0, -2, 1));

        if (scopedSingleSite == null) {
            final int modeStrokePx = Math.max(1, a.dp(1));
            vodModeBtn =
                    makeTvActionPill(
                            "订阅源搜索",
                            "search-mode-vod",
                            false,
                            false,
                            () -> switchSearchMode(PanSearchHub.MODE_SUBSCRIPTION));
            vodModeBtn.setTextSize(11.5f);
            vodModeBtn.setPadding(a.dp(12), 0, a.dp(12), 0);
            vodModeBtn.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return focusActiveFilterPill();
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return restoreLeftFocus();
                        return false;
                    });
            vodModeSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            vodModeBtn,
                            1.04f,
                            p -> {
                                GradientDrawable bg = (GradientDrawable) vodModeBtn.getBackground();
                                boolean sel = activeSearchMode == PanSearchHub.MODE_SUBSCRIPTION;
                                int restFill = sel ? BG_FILTER_SELECTED : BG_FILTER;
                                int restStroke = sel ? BORDER_FILTER_SELECTED : Color.TRANSPARENT;
                                int restText = sel ? TEXT_PRIMARY : TEXT_SECONDARY;
                                bg.setColor(FocusMotion.lerpColor(restFill, 0xfff5f5f7, p));
                                bg.setStroke(
                                        sel && p < 0.99f ? modeStrokePx : 0,
                                        FocusMotion.lerpColor(restStroke, Color.TRANSPARENT, p));
                                vodModeBtn.setTextColor(
                                        FocusMotion.lerpColor(restText, TEXT_ON_LIGHT, p));
                            });
            vodModeBtn.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) userMovedRightPaneFocus = true;
                        boolean sel = activeSearchMode == PanSearchHub.MODE_SUBSCRIPTION;
                        vodModeBtn.setTypeface(
                                null, (sel || focused) ? Typeface.BOLD : Typeface.NORMAL);
                        vodModeSpring.setFocused(focused);
                    });
            LinearLayout.LayoutParams vodLp = new LinearLayout.LayoutParams(-2, a.dp(28));
            vodLp.leftMargin = a.dp(6);
            rightHeader.addView(vodModeBtn, vodLp);

            panModeBtn =
                    makeTvActionPill(
                            "盘搜",
                            "search-mode-pan",
                            false,
                            false,
                            () -> switchSearchMode(PanSearchHub.MODE_PAN_SEARCH));
            panModeBtn.setTextSize(11.5f);
            panModeBtn.setPadding(a.dp(12), 0, a.dp(12), 0);
            panModeBtn.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return focusActiveFilterPill();
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && vodModeBtn != null) {
                            return vodModeBtn.requestFocus();
                        }
                        return false;
                    });
            panModeSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            panModeBtn,
                            1.04f,
                            p -> {
                                GradientDrawable bg = (GradientDrawable) panModeBtn.getBackground();
                                boolean sel = activeSearchMode == PanSearchHub.MODE_PAN_SEARCH;
                                int restFill = sel ? BG_FILTER_SELECTED : BG_FILTER;
                                int restStroke = sel ? BORDER_FILTER_SELECTED : Color.TRANSPARENT;
                                int restText = sel ? TEXT_PRIMARY : TEXT_SECONDARY;
                                bg.setColor(FocusMotion.lerpColor(restFill, 0xfff5f5f7, p));
                                bg.setStroke(
                                        sel && p < 0.99f ? modeStrokePx : 0,
                                        FocusMotion.lerpColor(restStroke, Color.TRANSPARENT, p));
                                panModeBtn.setTextColor(
                                        FocusMotion.lerpColor(restText, TEXT_ON_LIGHT, p));
                            });
            panModeBtn.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) userMovedRightPaneFocus = true;
                        boolean sel = activeSearchMode == PanSearchHub.MODE_PAN_SEARCH;
                        panModeBtn.setTypeface(
                                null, (sel || focused) ? Typeface.BOLD : Typeface.NORMAL);
                        panModeSpring.setFocused(focused);
                    });
            LinearLayout.LayoutParams panLp = new LinearLayout.LayoutParams(-2, a.dp(28));
            panLp.leftMargin = a.dp(6);
            rightHeader.addView(panModeBtn, panLp);

            panConfigBtn =
                    makeTvActionPill(
                            "盘搜配置",
                            "search-pan-config",
                            false,
                            false,
                            () -> PanSearchHub.showConfigDialog(a, this::onPanSearchConfigChanged));
            panConfigBtn.setTextSize(11.5f);
            panConfigBtn.setPadding(a.dp(11), 0, a.dp(11), 0);
            panConfigBtn.setVisibility(
                    activeSearchMode == PanSearchHub.MODE_PAN_SEARCH && !a.privateMode
                            ? View.VISIBLE
                            : View.GONE);
            panConfigBtn.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return focusActiveFilterPill();
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && panModeBtn != null) {
                            return panModeBtn.requestFocus();
                        }
                        return false;
                    });
            panConfigSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            panConfigBtn,
                            1.04f,
                            p -> {
                                GradientDrawable bg =
                                        (GradientDrawable) panConfigBtn.getBackground();
                                bg.setColor(FocusMotion.lerpColor(BG_FILTER, 0xfff5f5f7, p));
                                bg.setStroke(0, Color.TRANSPARENT);
                                panConfigBtn.setTextColor(
                                        FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                            });
            panConfigBtn.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) userMovedRightPaneFocus = true;
                        panConfigSpring.setFocused(focused);
                    });
            LinearLayout.LayoutParams cfgLp = new LinearLayout.LayoutParams(-2, a.dp(28));
            cfgLp.leftMargin = a.dp(6);
            rightHeader.addView(panConfigBtn, cfgLp);
            refreshSearchModeButtons();
        }

        groupScopeBtn =
                makeTvActionPill(
                        "全部分组", "search-group-scope", false, false, this::chooseSearchGroup);
        TvUiIcon.attach(a, groupScopeBtn, null, TvUiIcon.Kind.CHEVRON_DOWN, 10, 4);
        groupScopeBtn.setTextSize(11.5f);
        groupScopeBtn.setMinWidth(a.dp(74));
        groupScopeBtn.setMinimumWidth(a.dp(74));
        groupScopeBtn.setPadding(a.dp(11), 0, a.dp(11), 0);
        groupScopeBtn.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        return focusActiveFilterPill();
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (panConfigBtn != null && panConfigBtn.isShown()) {
                            return panConfigBtn.requestFocus();
                        }
                        if (panModeBtn != null && panModeBtn.isShown()) {
                            return panModeBtn.requestFocus();
                        }
                        return restoreLeftFocus();
                    }
                    return false;
                });
        final int groupIdleStrokePx = Math.max(1, a.dp(1));
        groupScopeSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        groupScopeBtn,
                        1.04f,
                        p -> {
                            GradientDrawable gbg = (GradientDrawable) groupScopeBtn.getBackground();
                            boolean filteredGroup = !activeSearchGroup.isEmpty();
                            int restFill = filteredGroup ? BG_FILTER_SELECTED : BG_FILTER;
                            int restStroke =
                                    filteredGroup ? BORDER_FILTER_SELECTED : Color.TRANSPARENT;
                            gbg.setColor(FocusMotion.lerpColor(restFill, 0xfff5f5f7, p));
                            gbg.setStroke(
                                    filteredGroup && p < 0.99f ? groupIdleStrokePx : 0,
                                    FocusMotion.lerpColor(restStroke, Color.TRANSPARENT, p));
                            groupScopeBtn.setTextColor(
                                    FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                        });
        groupScopeBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) userMovedRightPaneFocus = true;
                    groupScopeSpring.setFocused(focused);
                });
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(-2, a.dp(28));
        groupLp.leftMargin = a.dp(8);
        rightHeader.addView(groupScopeBtn, groupLp);
        refreshGroupScopeButton(collectAvailableSearchSites());

        exactMatchBtn =
                makeTvActionPill(
                        isExactSearchEnabled() ? "精准匹配" : "宽松匹配",
                        "search-exact-match",
                        false,
                        false,
                        this::toggleExactSearchMatch);
        exactMatchBtn.setTextSize(11.5f);
        exactMatchBtn.setMinWidth(a.dp(70));
        exactMatchBtn.setMinimumWidth(a.dp(70));
        exactMatchBtn.setPadding(a.dp(11), 0, a.dp(11), 0);
        exactMatchBtn.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (focusActiveFilterPill()) return true;
                        if (tvRecentContainer != null && tvRecentContainer.isShown()) {
                            View first = findFirstDiscoverCard(tvRecentContainer);
                            if (first == null) first = findFirstFocusable(tvRecentContainer);
                            if (first != null && first.requestFocus()) return true;
                        }
                        return false;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (groupScopeBtn != null && groupScopeBtn.isShown()) {
                            return groupScopeBtn.requestFocus();
                        }
                        if (panConfigBtn != null && panConfigBtn.isShown()) {
                            return panConfigBtn.requestFocus();
                        }
                        if (panModeBtn != null && panModeBtn.isShown()) {
                            return panModeBtn.requestFocus();
                        }
                        return restoreLeftFocus();
                    }
                    return false;
                });
        final int exactIdleStrokePx = Math.max(1, a.dp(1));
        exactMatchSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        exactMatchBtn,
                        1.04f,
                        p -> {
                            GradientDrawable ebg = (GradientDrawable) exactMatchBtn.getBackground();
                            boolean exact = isExactSearchEnabled();
                            int restFill = exact ? BG_FILTER_SELECTED : BG_FILTER;
                            int restStroke = exact ? BORDER_FILTER_SELECTED : Color.TRANSPARENT;
                            ebg.setColor(FocusMotion.lerpColor(restFill, 0xfff5f5f7, p));
                            ebg.setStroke(
                                    exact && p < 0.99f ? exactIdleStrokePx : 0,
                                    FocusMotion.lerpColor(restStroke, Color.TRANSPARENT, p));
                            exactMatchBtn.setTextColor(
                                    FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                        });
        exactMatchBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) userMovedRightPaneFocus = true;
                    exactMatchSpring.setFocused(focused);
                });
        LinearLayout.LayoutParams exactLp = new LinearLayout.LayoutParams(-2, a.dp(28));
        exactLp.leftMargin = a.dp(6);
        rightHeader.addView(exactMatchBtn, exactLp);
        refreshExactMatchButton();

        tvHeaderMeta = a.text("", 11.5f, TEXT_SECONDARY);
        tvHeaderMeta.setSingleLine(true);
        tvHeaderMeta.setIncludeFontPadding(false);
        tvHeaderMeta.setPadding(a.dp(11), a.dp(4), a.dp(11), a.dp(4));
        GradientDrawable metaPillBg = new GradientDrawable();
        metaPillBg.setColor(0x18ffffff);
        metaPillBg.setCornerRadius(a.dp(12));
        tvHeaderMeta.setBackground(metaPillBg);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-2, -2);
        metaLp.leftMargin = a.dp(10);
        rightHeader.addView(tvHeaderMeta, metaLp);
        right.addView(rightHeader, new LinearLayout.LayoutParams(-1, -2));

        // Horizontal Source Filter Pills
        filterScrollView = new HorizontalScrollView(a);
        filterScrollView.setTag("search-source-scroll");
        filterScrollView.setHorizontalScrollBarEnabled(false);
        filterScrollView.setFocusable(false);
        filterScrollView.setFocusableInTouchMode(false);
        filterScrollView.setClipChildren(true);
        filterScrollView.setClipToPadding(true);
        sourceFilters = a.row();
        sourceFilters.setGravity(Gravity.CENTER_VERTICAL);
        sourceFilters.setClipChildren(false);
        sourceFilters.setClipToPadding(false);
        sourceFilters.setPadding(a.dp(6), a.dp(4), a.dp(8), a.dp(4));
        filterScrollView.addView(sourceFilters);
        filterScrollView.setVisibility(View.GONE);
        filterScrollView.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        LinearLayout.LayoutParams filterScrollLp = new LinearLayout.LayoutParams(-1, filterBarH);
        filterScrollLp.topMargin = filterBarTop;
        right.addView(filterScrollView, filterScrollLp);

        // Status line
        status =
                a.text(
                        activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                                ? "输入关键词，搜索自配 PanSou、自定义接口与订阅盘搜源"
                                : "输入关键词，搜索已启用的订阅影视源",
                        12,
                        TEXT_MUTED);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setIncludeFontPadding(false);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-1, -2);
        statusLp.topMargin = a.dp(2);
        statusLp.bottomMargin = a.dp(3);
        right.addView(status, statusLp);

        // Title Suggestions (public mode only, honors acceptsTitleSuggestions)
        suggestionScroll = new HorizontalScrollView(a);
        suggestionScroll.setTag("search-title-suggestions");
        suggestionScroll.setHorizontalScrollBarEnabled(false);
        suggestionScroll.setFocusable(false);
        suggestionScroll.setFocusableInTouchMode(false);
        suggestionScroll.setClipChildren(true);
        suggestionScroll.setClipToPadding(true);
        titleSuggestions = a.row();
        titleSuggestions.setGravity(Gravity.CENTER_VERTICAL);
        titleSuggestions.setClipChildren(false);
        titleSuggestions.setClipToPadding(false);
        titleSuggestions.setPadding(a.dp(6), a.dp(4), a.dp(8), a.dp(4));
        suggestionScroll.addView(titleSuggestions);
        suggestionScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams sugLp = new LinearLayout.LayoutParams(-1, sugBarH);
        sugLp.topMargin = a.dp(2);
        sugLp.bottomMargin = sugBarBottom;
        right.addView(suggestionScroll, sugLp);

        // Result Body container (also referenced by IME suspension/resume slice!)
        resultBody = a.vertical();
        resultBody.setClipChildren(false);
        resultBody.setClipToPadding(false);
        right.addView(resultBody, new LinearLayout.LayoutParams(-1, 0, 1));

        // 1) Recent Searches + Trending Recommendations Scroll Container (empty query state)
        tvRecentScroll = new TvScrollView(a);
        tvRecentScroll.setFocusFrameEnabled(false);
        tvRecentScroll.setTag("tv-search-discover-scroll");
        tvRecentScroll.setVerticalScrollBarEnabled(false);
        tvRecentScroll.setFocusable(false);
        tvRecentScroll.setFocusableInTouchMode(false);
        tvRecentScroll.setClipChildren(true);
        tvRecentScroll.setClipToPadding(false);
        tvRecentContainer = a.vertical();
        tvRecentContainer.setClipChildren(false);
        tvRecentContainer.setClipToPadding(false);
        tvRecentContainer.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(10));
        tvRecentScroll.addView(tvRecentContainer, new ScrollView.LayoutParams(-1, -2));
        resultBody.addView(tvRecentScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        // 2) State container (searching / empty / all-fail / per-source
        // error)
        tvStateContainer = a.vertical();
        tvStateContainer.setClipChildren(false);
        tvStateContainer.setClipToPadding(false);
        tvStateContainer.setPadding(a.dp(16), a.dp(18), a.dp(16), a.dp(18));
        GradientDrawable stateCardBg = new GradientDrawable();
        stateCardBg.setColor(BG_PANEL);
        stateCardBg.setCornerRadius(a.dp(14));
        tvStateContainer.setBackground(stateCardBg);
        emptyResult = a.text("", 14, TEXT_SECONDARY);
        emptyResult.setLineSpacing(a.dp(4), 1f);
        tvStateContainer.addView(emptyResult, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout stateActions = a.row();
        stateActions.setGravity(Gravity.CENTER_VERTICAL);
        stateActions.setClipChildren(false);
        stateActions.setClipToPadding(false);
        stateActions.setPadding(a.dp(4), a.dp(4), a.dp(6), a.dp(4));
        LinearLayout.LayoutParams stateActLp = new LinearLayout.LayoutParams(-1, -2);
        stateActLp.topMargin = a.dp(14);
        tvStateContainer.addView(stateActions, stateActLp);

        retryAllBtn =
                makeTvActionPill(
                        "重试全部来源",
                        "search-retry-all",
                        true,
                        () -> submitInternal(false, activeFilter, true));
        retryAllBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams raLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        raLp.rightMargin = a.dp(10);
        stateActions.addView(retryAllBtn, raLp);

        retrySource = makeTvActionPill("重新搜索此源", "search-retry-source", false, this::retrySelected);
        retrySource.setVisibility(View.GONE);
        stateActions.addView(retrySource, new LinearLayout.LayoutParams(-2, a.dp(38)));

        tvStateContainer.setVisibility(View.GONE);
        LinearLayout.LayoutParams stateWrapLp = new LinearLayout.LayoutParams(-1, -2);
        stateWrapLp.topMargin = a.dp(8);
        resultBody.addView(tvStateContainer, stateWrapLp);

        // 3) RecyclerView 2:3 Poster Wall (DiffUtil incremental updates, zero flash, zero focus
        // steal)
        tvResultRecycler = new RecyclerView(a);
        tvResultRecycler.setTag("tv-search-results-wall");
        tvResultRecycler.setHasFixedSize(true);
        tvResultRecycler.setItemViewCacheSize(8);
        tvResultRecycler.setClipToPadding(false);
        tvResultRecycler.setClipChildren(false);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            tvResultRecycler.setOutlineProvider(
                    new android.view.ViewOutlineProvider() {
                        @Override
                        public void getOutline(View view, android.graphics.Outline outline) {
                            outline.setRect(
                                    0,
                                    0,
                                    Math.max(1, view.getWidth()),
                                    Math.max(1, view.getHeight()));
                        }
                    });
            tvResultRecycler.setClipToOutline(true);
        }
        tvResultRecycler.setItemAnimator(null);
        tvResultRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        tvResultRecycler.setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(12));
        tvResultLayout = new GridLayoutManager(a, columns);
        tvResultLayout.setSpanSizeLookup(
                new GridLayoutManager.SpanSizeLookup() {
                    @Override
                    public int getSpanSize(int position) {
                        return 1;
                    }
                });
        tvResultRecycler.setLayoutManager(tvResultLayout);
        tvResultAdapter = new TvSearchPosterAdapter();
        tvResultRecycler.setAdapter(tvResultAdapter);
        tvResultRecycler.setVisibility(View.GONE);
        resultBody.addView(tvResultRecycler, new LinearLayout.LayoutParams(-1, 0, 1));

        // 4) Compact Footer Bar (Load more / pagination / cap hint)
        tvFooterRow = a.row();
        tvFooterRow.setGravity(Gravity.CENTER_VERTICAL);
        tvFooterRow.setClipChildren(false);
        tvFooterRow.setClipToPadding(false);
        tvFooterRow.setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(6));
        moreResults =
                makeTvActionPill(
                        "读取来源更多结果", "search-more-results", false, () -> triggerMoreResults());
        moreResults.setVisibility(View.GONE);
        LinearLayout.LayoutParams mrLp =
                new LinearLayout.LayoutParams(-2, a.dp(fontScale > 1.15f ? 32 : 36));
        mrLp.rightMargin = a.dp(12);
        tvFooterRow.addView(moreResults, mrLp);

        resultHint = a.text("", 11.5f, TEXT_MUTED);
        resultHint.setSingleLine(true);
        resultHint.setEllipsize(TextUtils.TruncateAt.END);
        resultHint.setVisibility(View.GONE);
        tvFooterRow.addView(resultHint, new LinearLayout.LayoutParams(0, -2, 1));
        tvFooterRow.setVisibility(View.GONE);
        resultBody.addView(tvFooterRow, new LinearLayout.LayoutParams(-1, -2));

        resultScroll = null;

        if (!a.privateMode) {
            HotTitleCatalog.ensureLoadedAsync(a);
            TvCuratedHome.loadAsync(
                    a,
                    catalog -> {
                        if (current() && !a.privateMode && catalog != null && catalog.live) {
                            HotTitleCatalog.applyToIndex(a, catalog);
                            if (!submitted.isEmpty()) return;
                            if (tvRecentContainer != null
                                    && tvRecentContainer.getVisibility() == View.VISIBLE
                                    && focusedTag(tvRecentContainer) == null) {
                                showTvHistory();
                            }
                            if (keyboard != null
                                    && TvSearchMatcher.isBlankQuery(keyboard.query())
                                    && focusedTag(tvLeftSuggestions) == null) {
                                populateTvDefaultLeftSuggestions();
                            }
                        }
                    });
        }
        rebuildKeys();
        if (reuse && tvLeftCollapsed) {
            applyTvPaneStateImmediate();
        }
        updateResultHeader();
        if (reuse) {
            edited = submitted;
            syncInputForRestoredState(restoredCandidatePage);
            restoringResults = true;
            renderFilters();
            renderResults();
            if (sourceCount > 0 && finished < sourceCount) {
                updateStatus(sourceCount);
            } else {
                status.setText("已恢复上次搜索结果 · " + matched + " 个来源有结果");
            }
        } else {
            changed();
            showHistory();
            if (searchAgain && !TvSearchMatcher.isBlankQuery(restored)) submit();
            if (restoredCandidatePage != 0) {
                candidatePage = restoredCandidatePage;
                renderCandidates();
            }
        }
        if (pendingRestoredResultFocus) {
            a.tvInitialFocus = null;
        } else if (tvLeftCollapsed) {
            Button tab = filterButtons.get(activeFilter);
            if (tab == null) tab = filterButtons.get("");
            a.tvInitialFocus = (tab != null && tab.isShown()) ? tab : input;
        } else {
            a.tvInitialFocus = input;
        }
    }

    private void buildLegacyLayout(
            boolean reuse, String restored, boolean searchAgain, int restoredCandidatePage) {
        a.body.setPadding(a.dp(32), a.dp(14), a.dp(32), a.dp(16));
        LinearLayout split = a.row();
        split.setGravity(Gravity.TOP);
        int height =
                Math.max(
                        260,
                        Math.round(a.windowHeight() / a.getResources().getDisplayMetrics().density)
                                - 30);
        a.body.addView(split, new LinearLayout.LayoutParams(-1, a.dp(height)));
        LinearLayout left = a.vertical();
        left.setPadding(a.dp(4), a.dp(6), a.dp(30), a.dp(10));
        TvScrollView keyboardScroll = new TvScrollView(a);
        keyboardScroll.setFocusFrameEnabled(false);
        keyboardScroll.setTag("search-keyboard-scroll");
        keyboardScroll.setVerticalScrollBarEnabled(false);
        keyboardScroll.setClipChildren(false);
        keyboardScroll.setClipToPadding(false);
        keyboardScroll.addView(left, new ScrollView.LayoutParams(-1, -2));
        split.addView(keyboardScroll, new LinearLayout.LayoutParams(a.dp(294), -1));
        tvLeftInnerWidthPx = Math.max(a.dp(180), a.dp(294 - 34));
        float availableWidth = a.windowWidth() / a.getResources().getDisplayMetrics().density - 358;
        columns = TvLayoutPolicy.searchColumns(availableWidth);
        int rightInnerPx = Math.max(a.dp(240), a.windowWidth() - a.dp(358 + 12));
        tvResultColumnWidthPx =
                Math.max(a.dp(92), (rightInnerPx - columns * a.dp(11)) / Math.max(1, columns));
        LinearLayout headingRow = a.row();
        headingRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = a.text("搜索所有片源", 22, MainActivity.WHITE);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine(true);
        headingRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (MainActivity.isVoiceRecognitionAvailable(a)) {
            Button voiceBtn = a.navButton("语音", "search-voice-button", this::triggerVoiceSearch);
            voiceBtn.setTextSize(12);
            voiceBtn.setMinHeight(a.dp(30));
            voiceBtn.setMinimumHeight(a.dp(30));
            voiceBtn.setPadding(a.dp(10), a.dp(3), a.dp(10), a.dp(3));
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(-2, a.dp(30));
            vLp.rightMargin = a.dp(6);
            headingRow.addView(voiceBtn, vLp);
        }
        Button qrBtn = a.navButton("扫码输入", "search-qr-button", () -> showQrDialog(false));
        qrBtn.setTextSize(12);
        qrBtn.setMinHeight(a.dp(30));
        qrBtn.setMinimumHeight(a.dp(30));
        qrBtn.setPadding(a.dp(10), a.dp(3), a.dp(10), a.dp(3));
        headingRow.addView(qrBtn, new LinearLayout.LayoutParams(-2, a.dp(30)));
        left.addView(headingRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(left, 12);
        input = createSearchEditText(false);
        left.addView(input, new LinearLayout.LayoutParams(-1, a.dp(46)));
        a.gap(left, 6);
        composition = a.text("", 12, MainActivity.MUTED);
        composition.setSingleLine(true);
        composition.setPadding(a.dp(2), a.dp(5), 0, 0);
        left.addView(composition, new LinearLayout.LayoutParams(-1, a.dp(25)));
        candidates = a.row();
        left.addView(candidates, new LinearLayout.LayoutParams(-1, a.dp(34)));
        LinearLayout modes = a.row();
        left.addView(modes, new LinearLayout.LayoutParams(-1, a.dp(38)));
        modeButton(modes, "拼音", PinyinKeyboardModel.Mode.PINYIN, 0);
        modeButton(modes, "字母", PinyinKeyboardModel.Mode.LETTERS, 0);
        modeButton(modes, "数字", PinyinKeyboardModel.Mode.NUMBERS, 0);
        keys = a.vertical();
        left.addView(keys);
        a.gap(left, 5);
        LinearLayout editing = a.row();
        left.addView(editing);
        keyButtonFixedWidth(
                editing,
                "空格",
                "search-space",
                () -> {
                    keyboard.space();
                    changed();
                },
                1,
                0);
        keyButtonFixedWidth(
                editing,
                "删除",
                "search-delete",
                () -> {
                    keyboard.backspace();
                    changed();
                },
                1,
                0);
        keyButtonFixedWidth(
                editing,
                "清空",
                "search-clear",
                () -> {
                    keyboard.clear();
                    changed();
                },
                1,
                0);
        Button submit = a.button("立即搜索", "search-submit", () -> submit());
        submit.setTextSize(15);
        submit.setMinHeight(a.dp(40));
        submit.setMinimumHeight(a.dp(40));
        submit.setPadding(a.dp(8), a.dp(5), a.dp(8), a.dp(5));
        LinearLayout.LayoutParams submitSize = new LinearLayout.LayoutParams(-1, a.dp(42));
        submitSize.topMargin = a.dp(8);
        left.addView(submit, submitSize);
        LinearLayout right = a.vertical();
        split.addView(right, new LinearLayout.LayoutParams(0, -1, 1));
        status = a.text("输入关键词后自动搜索已启用的片源。", 14, MainActivity.MUTED);
        status.setMinHeight(a.dp(30));
        right.addView(status);
        HorizontalScrollView filterScroll = new HorizontalScrollView(a);
        filterScroll.setTag("search-source-scroll");
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setClipChildren(true);
        filterScroll.setClipToPadding(true);
        sourceFilters = a.row();
        sourceFilters.setClipChildren(false);
        sourceFilters.setClipToPadding(false);
        sourceFilters.setPadding(a.dp(4), a.dp(5), a.dp(4), a.dp(5));
        filterScroll.addView(sourceFilters);
        right.addView(filterScroll, new LinearLayout.LayoutParams(-1, a.dp(46)));
        resultScroll = new TvScrollView(a);
        resultScroll.setTag("global-search-results");
        resultScroll.setClipToPadding(false);
        resultBody = a.vertical();
        resultBody.setPadding(a.dp(6), a.dp(12), a.dp(6), a.dp(28));
        resultScroll.addView(resultBody);
        right.addView(resultScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        rebuildKeys();
        if (reuse) {
            edited = submitted;
            syncInputForRestoredState(restoredCandidatePage);
            resetGrid();
            restoringResults = true;
            renderFilters();
            renderResults();
            if (sourceCount > 0 && finished < sourceCount) {
                updateStatus(sourceCount);
            } else {
                status.setText("已恢复上次结果 · " + matched + " 个来源有结果，可点立即搜索刷新");
            }
        } else {
            changed();
            showHistory();
            if (searchAgain && !restored.trim().isEmpty()) submit();
            if (restoredCandidatePage != 0) {
                candidatePage = restoredCandidatePage;
                renderCandidates();
            }
        }
    }

    private EditText createSearchEditText(boolean tvStyle) {
        EditText field =
                new EditText(a, null, 0) {
                    @Override
                    public boolean onCheckIsTextEditor() {
                        // Some TV firmware opens the IME whenever focus lands on an editor,
                        // even with showSoftInputOnFocus disabled. Focus is for the D-pad first.
                        return imeActive
                                && input == this
                                && current()
                                && super.onCheckIsTextEditor();
                    }

                    @Override
                    public android.view.inputmethod.InputConnection onCreateInputConnection(
                            android.view.inputmethod.EditorInfo info) {
                        if (!imeActive || input != this || !current()) return null;
                        android.view.inputmethod.InputConnection base =
                                super.onCreateInputConnection(info);
                        if (base == null) return null;
                        final EditText owner = this;
                        final int connectionGeneration = imeShowGeneration;
                        if (!imeSoftInputConfirmed && !imeNudgePosted && imeNudgeCount < 2) {
                            imeNudgePosted = true;
                            imeNudgeCount++;
                            owner.post(
                                    () -> {
                                        if (connectionGeneration == imeShowGeneration) {
                                            imeNudgePosted = false;
                                        }
                                        if (!current()
                                                || !imeActive
                                                || imeSoftInputConfirmed
                                                || connectionGeneration != imeShowGeneration
                                                || input != owner
                                                || !owner.hasFocus()
                                                || !owner.hasWindowFocus()) {
                                            return;
                                        }
                                        android.view.inputmethod.InputMethodManager mgr =
                                                (android.view.inputmethod.InputMethodManager)
                                                        a.getSystemService(
                                                                android.content.Context
                                                                        .INPUT_METHOD_SERVICE);
                                        if (mgr != null && mgr.showSoftInput(owner, 0)) {
                                            imeSoftInputConfirmed = true;
                                        }
                                    });
                        }
                        return new android.view.inputmethod.InputConnectionWrapper(base, false) {
                            private boolean edit(ImeEdit change) {
                                if (!current()
                                        || !imeActive
                                        || input != owner
                                        || connectionGeneration != imeShowGeneration) return false;
                                imeConnectionDepth++;
                                try {
                                    return change.run();
                                } finally {
                                    imeConnectionDepth--;
                                    captureImeUpdate();
                                }
                            }

                            @Override
                            public boolean setComposingText(CharSequence text, int cursor) {
                                return edit(() -> super.setComposingText(text, cursor));
                            }

                            @Override
                            public boolean setComposingRegion(int start, int end) {
                                return edit(() -> super.setComposingRegion(start, end));
                            }

                            @Override
                            public boolean commitText(CharSequence text, int cursor) {
                                return edit(() -> super.commitText(text, cursor));
                            }

                            @Override
                            public boolean finishComposingText() {
                                return edit(() -> super.finishComposingText());
                            }

                            @Override
                            public boolean setSelection(int start, int end) {
                                return edit(() -> super.setSelection(start, end));
                            }

                            @Override
                            public boolean deleteSurroundingText(int before, int after) {
                                return edit(() -> super.deleteSurroundingText(before, after));
                            }
                        };
                    }

                    @Override
                    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_BACK && imeActive) {
                            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                                finishSystemIme(false);
                                hideSystemIme();
                                setCursorVisible(false);
                                setShowSoftInputOnFocus(false);
                            }
                            return true;
                        }
                        return super.onKeyPreIme(keyCode, event);
                    }

                    @Override
                    public boolean onKeyDown(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                && !imeActive
                                && tvLeftSuggestionScroll != null
                                && tvLeftSuggestionScroll.isShown()
                                && tvLeftSuggestions.getChildCount() > 0
                                && tvLeftSuggestions.getChildAt(0).requestFocus()) return true;
                        if (imeActive
                                && (keyCode == KeyEvent.KEYCODE_ENTER
                                        || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                            if (event.getRepeatCount() == 0) {
                                finishSystemIme(true);
                                hideSystemIme();
                                submit();
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == KeyEvent.KEYCODE_ENTER
                                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            if (event.getRepeatCount() == 0) {
                                performClick();
                            }
                            return true;
                        }
                        if (tvStyle && !imeActive) {
                            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                if (tvVoiceIconBtn != null
                                        && tvVoiceIconBtn.isShown()
                                        && tvVoiceIconBtn.isFocusable()) {
                                    return tvVoiceIconBtn.requestFocus();
                                }
                                if (tvQrIconBtn != null
                                        && tvQrIconBtn.isShown()
                                        && tvQrIconBtn.isFocusable()) {
                                    return tvQrIconBtn.requestFocus();
                                }
                                return focusRightFromLeft();
                            }
                            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                    || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                                return true;
                            }
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                                || (!imeActive
                                        && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))) {
                            return false;
                        }
                        return super.onKeyDown(keyCode, event);
                    }

                    @Override
                    public boolean onKeyUp(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == KeyEvent.KEYCODE_ENTER
                                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            return true;
                        }
                        if (tvStyle && !imeActive) {
                            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                if (tvVoiceIconBtn != null
                                        && tvVoiceIconBtn.isShown()
                                        && tvVoiceIconBtn.isFocusable()) {
                                    return tvVoiceIconBtn.requestFocus();
                                }
                                if (tvQrIconBtn != null
                                        && tvQrIconBtn.isShown()
                                        && tvQrIconBtn.isFocusable()) {
                                    return tvQrIconBtn.requestFocus();
                                }
                                return focusRightFromLeft();
                            }
                            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                    || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                                return true;
                            }
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                                || (!imeActive
                                        && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))) {
                            return false;
                        }
                        return super.onKeyUp(keyCode, event);
                    }
                };
        field.setTextSize(tvStyle ? 14.5f : 18);
        field.setTextColor(TEXT_PRIMARY);
        field.setHintTextColor(TEXT_MUTED);
        field.setHint(
                tvStyle
                        ? (MainActivity.isVoiceRecognitionAvailable(a)
                                ? "输入片名 · 语音或双击输入法"
                                : "输入片名 · 双击输入法")
                        : "输入片名…（双击调出输入法）");
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setIncludeFontPadding(false);
        field.setTag("primary");
        field.setContentDescription("搜索内容");
        field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        field.setShowSoftInputOnFocus(false);
        field.setCursorVisible(false);
        field.setEllipsize(tvStyle ? TextUtils.TruncateAt.END : TextUtils.TruncateAt.START);
        field.setPadding(
                tvStyle ? a.dp(2) : a.dp(12),
                tvStyle ? 0 : a.dp(6),
                tvStyle ? a.dp(2) : a.dp(10),
                tvStyle ? 0 : a.dp(6));
        field.setBackground(tvStyle ? null : a.bg(0xff29292e, 10));
        UiCompat.setDefaultFocusHighlightEnabled(field, false);
        field.setFocusable(true);
        field.setFocusableInTouchMode(true);
        field.setClickable(true);
        final int capsuleFocusStrokePx = Math.max(2, a.dp(1.8f));
        if (tvStyle && tvInputCapsule != null) {
            tvInputCapsuleSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            tvInputCapsule,
                            1.022f,
                            p -> {
                                if (tvInputCapsuleBg != null) {
                                    tvInputCapsuleBg.setColor(
                                            FocusMotion.lerpColor(BG_FIELD, BG_FIELD_FOCUS, p));
                                    tvInputCapsuleBg.setStroke(
                                            p > 0.25f ? capsuleFocusStrokePx : 0,
                                            FocusMotion.lerpColor(
                                                    Color.TRANSPARENT, TvV17Theme.FOCUS, p));
                                }
                                tvSearchGlyphFocusProgress = p;
                                if (tvSearchGlyph != null) tvSearchGlyph.invalidate();
                            });
        }
        field.setOnFocusChangeListener(
                (v, f) -> {
                    if (f) {
                        lastLeftFocusTag = "primary";
                    } else {
                        // A press on a previous focus epoch must not pair with the next press.
                        lastInputClickMs = 0L;
                        if (pendingInputClick != null) {
                            a.ui.removeCallbacks(pendingInputClick);
                            pendingInputClick = null;
                        }
                    }
                    if (!f && imeActive) {
                        finishSystemIme(false);
                        field.setCursorVisible(false);
                        field.setShowSoftInputOnFocus(false);
                        hideSystemIme();
                    }
                    if (tvStyle) {
                        if (tvInputCapsuleSpring != null) {
                            tvInputCapsuleSpring.setFocused(f);
                        } else {
                            if (tvInputCapsuleBg != null) {
                                tvInputCapsuleBg.setColor(f ? BG_FIELD_FOCUS : BG_FIELD);
                                tvInputCapsuleBg.setStroke(
                                        f ? capsuleFocusStrokePx : 0,
                                        f ? TvV17Theme.FOCUS : Color.TRANSPARENT);
                            }
                            if (tvSearchGlyph != null) tvSearchGlyph.invalidate();
                        }
                    } else {
                        FocusMotion.style(
                                a,
                                field,
                                f,
                                0xff29292e,
                                0xff35353e,
                                10,
                                MainActivity.WHITE,
                                MainActivity.WHITE,
                                true,
                                1.01f);
                    }
                });
        field.setOnClickListener(v -> handleInputClick());
        field.setOnEditorActionListener(
                (v, actionId, event) -> {
                    finishSystemIme(true);
                    hideSystemIme();
                    submit();
                    return true;
                });
        field.addTextChangedListener(
                new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(android.text.Editable s) {
                        if (!current() || syncingInput || keyboard == null) return;
                        syncSearchInputEllipsize();
                        if (imeActive) {
                            if (imeConnectionDepth == 0) {
                                if (pendingImeRead != null) a.ui.removeCallbacks(pendingImeRead);
                                pendingImeRead =
                                        () -> {
                                            pendingImeRead = null;
                                            captureImeUpdate();
                                        };
                                a.ui.post(pendingImeRead);
                            }
                            return;
                        } else {
                            imeDraft.clear();
                            keyboard.set(s == null ? "" : s.toString());
                        }
                        updateAfterImeInput();
                    }
                });
        field.setOnKeyListener((v, key, event) -> physicalKey(key, event));
        return field;
    }

    private Button makeTvActionPill(
            String label, final String tag, final boolean primary, final Runnable action) {
        return makeTvActionPill(label, tag, primary, true, action);
    }

    private Button makeTvActionPill(
            String label,
            final String tag,
            final boolean primary,
            final boolean bindDefaultSpring,
            final Runnable action) {
        final Button b = new Button(a);
        b.setText(label);
        b.setTag(tag);
        b.setContentDescription(label);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setSingleLine(true);
        b.setMinWidth(a.dp(92));
        b.setMinimumWidth(a.dp(92));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(13);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(a.dp(16), 0, a.dp(16), 0);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(10));
        bg.setColor(primary ? BG_FILTER_SELECTED : BG_FILTER);
        b.setBackground(bg);
        b.setTextColor(TEXT_PRIMARY);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setClickable(true);
        b.setOnClickListener(
                v -> {
                    if (current()) action.run();
                });
        if (bindDefaultSpring) {
            final int restFill = primary ? BG_FILTER_SELECTED : BG_FILTER;
            final FocusMotion.SpringHandle pillSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            b,
                            1.04f,
                            p -> {
                                bg.setColor(FocusMotion.lerpColor(restFill, TvV17Theme.FOCUS, p));
                                b.setTextColor(
                                        FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                            });
            b.setOnFocusChangeListener((v, focused) -> pillSpring.setFocused(focused));
        }
        b.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (b == retryAllBtn || b == retrySource || b == moreResults) {
                            return restoreLeftFocus();
                        }
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (b == moreResults
                                && tvResultRecycler != null
                                && tvResultRecycler.getVisibility() == View.VISIBLE
                                && tvResultAdapter != null
                                && tvResultAdapter.getItemCount() > 0) {
                            focusCardAt(tvResultAdapter.getItemCount() - 1);
                            return true;
                        }
                        if (b == retryAllBtn || b == retrySource) {
                            return focusActiveFilterPill();
                        }
                    }
                    return false;
                });
        return b;
    }

    private void addTvCommandButton(
            LinearLayout row,
            String label,
            final String tag,
            final boolean accent,
            int fixedW,
            int heightPx,
            final Runnable action) {
        final Button b = new Button(a);
        b.setText(label);
        b.setTag(tag);
        b.setContentDescription(label);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(12.5f);
        b.setTypeface(null, accent ? Typeface.BOLD : Typeface.NORMAL);
        b.setPadding(a.dp(2), 0, a.dp(2), 0);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            b.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
            b.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        }
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(8));
        bg.setColor(accent ? BG_FILTER_SELECTED : BG_KEY);
        b.setBackground(bg);
        b.setTextColor(TEXT_PRIMARY);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setClickable(true);
        b.setOnClickListener(
                v -> {
                    if (!current()) return;
                    if ("search-clear".equals(tag)) imeDraft.clear();
                    if (imeDraft.composing()) {
                        a.toast("输入法文字尚未确认，请双击输入框继续或取消");
                        return;
                    }
                    action.run();
                });
        final int restFill = accent ? BG_FILTER_SELECTED : BG_KEY;
        final FocusMotion.SpringHandle cmdSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        b,
                        1.042f,
                        p -> {
                            bg.setColor(FocusMotion.lerpColor(restFill, TvV17Theme.FOCUS, p));
                            b.setTextColor(FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                        });
        b.setOnFocusChangeListener(
                (v, focus) -> {
                    if (focus) lastLeftFocusTag = tag;
                    cmdSpring.setFocused(focus);
                });
        b.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (accent
                            && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        return focusRightFromLeft();
                    }
                    return physicalKey(keyCode, event);
                });
        int halfGapPx =
                tvLeftMetrics != null ? Math.max(1, a.dp(tvLeftMetrics.cmdGapHDp / 2f)) : a.dp(3);
        LinearLayout.LayoutParams lp =
                fixedW > 0
                        ? new LinearLayout.LayoutParams(fixedW, heightPx)
                        : new LinearLayout.LayoutParams(0, heightPx, 1f);
        lp.setMargins(halfGapPx, 0, halfGapPx, 0);
        row.addView(b, lp);
    }

    static boolean shouldAutoCollapseLeftPanelOnSubmit(
            boolean tvDevice, boolean remember, boolean focusFirstOnResult, boolean hasQuery) {
        return tvDevice && hasQuery && (remember || focusFirstOnResult);
    }

    static boolean shouldAutoCollapseOnFocusLeaveKeyboard(
            boolean tvDevice,
            boolean alreadyCollapsed,
            boolean oldInLeftPanel,
            boolean newInRightPanel) {
        return tvDevice && !alreadyCollapsed && oldInLeftPanel && newInRightPanel;
    }

    static boolean shouldAutoExpandOnLeftBoundary(
            boolean tvDevice, boolean leftCollapsed, boolean atLeftBoundary) {
        return tvDevice && leftCollapsed && atLeftBoundary;
    }

    static boolean shouldFocusRightFromLeftPanelBoundary(
            boolean tvDevice,
            boolean leftCollapsed,
            boolean imeEditingInput,
            boolean hasSameRowRightSiblingInLeftPanel) {
        return tvDevice && !leftCollapsed && !imeEditingInput && !hasSameRowRightSiblingInLeftPanel;
    }

    static boolean rectanglesShareRow(int aTop, int aBottom, int bTop, int bBottom) {
        int minH = Math.min(aBottom - aTop, bBottom - bTop);
        if (minH <= 0) return false;
        int overlap = Math.min(aBottom, bBottom) - Math.max(aTop, bTop);
        return overlap > 0 && overlap * 4 >= minH;
    }

    private static boolean isSameRowRightNeighbor(ViewGroup container, View focused, View cand) {
        if (container == null || focused == null || cand == null || cand == focused) return false;
        if (!isFocusInside(container, cand)) return false;
        android.graphics.Rect aRect = new android.graphics.Rect();
        android.graphics.Rect bRect = new android.graphics.Rect();
        focused.getDrawingRect(aRect);
        cand.getDrawingRect(bRect);
        try {
            container.offsetDescendantRectToMyCoords(focused, aRect);
            container.offsetDescendantRectToMyCoords(cand, bRect);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        return bRect.left >= aRect.left
                && rectanglesShareRow(aRect.top, aRect.bottom, bRect.top, bRect.bottom);
    }

    private static boolean isSameRowLeftNeighbor(ViewGroup container, View focused, View cand) {
        if (container == null || focused == null || cand == null || cand == focused) return false;
        if (!isFocusInside(container, cand)) return false;
        android.graphics.Rect aRect = new android.graphics.Rect();
        android.graphics.Rect bRect = new android.graphics.Rect();
        focused.getDrawingRect(aRect);
        cand.getDrawingRect(bRect);
        try {
            container.offsetDescendantRectToMyCoords(focused, aRect);
            container.offsetDescendantRectToMyCoords(cand, bRect);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        return bRect.right <= aRect.right
                && rectanglesShareRow(aRect.top, aRect.bottom, bRect.top, bRect.bottom);
    }

    private void syncSearchInputEllipsize() {
        if (!a.isTvDevice() || input == null) return;
        android.text.Editable text = input.getText();
        TextUtils.TruncateAt desired =
                (text == null || text.length() == 0)
                        ? TextUtils.TruncateAt.END
                        : TextUtils.TruncateAt.START;
        if (input.getEllipsize() != desired) {
            input.setEllipsize(desired);
        }
    }

    private void recomputeTvPosterWallMetrics(float activeRightWidthDp) {
        if (!a.isTvDevice() || activeRightWidthDp <= 0f || tvSplitHeightPx <= 0) return;
        int nextColumns = computeTvSearchColumns(activeRightWidthDp, tvFontScale);
        int rightWidthPx = a.dp(Math.round(activeRightWidthDp));
        tvResultColumnWidthPx =
                Math.max(a.dp(92), (rightWidthPx - a.dp(8)) / Math.max(1, nextColumns));
        int maxPosterH = Math.max(a.dp(108), tvSplitHeightPx - tvRightChromePx - tvCardChromePx);
        int rawPosterW = Math.max(a.dp(76), tvResultColumnWidthPx - tvCellOuterMarginPx - a.dp(12));
        int cappedPosterW = Math.max(a.dp(72), Math.round(maxPosterH / 1.5f));
        int nextPosterW = Math.min(rawPosterW, cappedPosterW);
        int nextPosterH = Math.round(nextPosterW * 1.5f);
        boolean spanChanged = nextColumns != columns;
        boolean sizeChanged =
                nextPosterW != tvCardPosterWidthPx || nextPosterH != tvCardPosterHeightPx;
        columns = nextColumns;
        tvCardPosterWidthPx = nextPosterW;
        tvCardPosterHeightPx = nextPosterH;
        if (tvResultLayout != null && spanChanged) {
            tvResultLayout.setSpanCount(columns);
        }
        if (tvResultAdapter != null && (spanChanged || sizeChanged)) {
            tvResultAdapter.refreshThemeAndSizes(tvResultRecycler);
        }
    }

    private static boolean isFocusInside(ViewGroup group, View focus) {
        if (group == null || focus == null) return false;
        ViewParent p = focus == group ? group : focus.getParent();
        if (focus == group) return true;
        while (p != null) {
            if (p == group) return true;
            p = p.getParent();
        }
        return false;
    }

    private void observePaneFocus(FrameLayout split, ViewGroup left, ViewGroup right) {
        android.view.ViewTreeObserver.OnGlobalFocusChangeListener splitFocusCollapseSync =
                (oldView, next) -> {
                    if (suppressGlobalCollapseSync
                            || !current()
                            || !shouldAutoCollapseOnFocusLeaveKeyboard(
                                    a.isTvDevice(),
                                    tvLeftCollapsed,
                                    isFocusInside(left, oldView),
                                    isFocusInside(right, next))) return;
                    if (oldView.getTag() instanceof String)
                        lastLeftFocusTag = (String) oldView.getTag();
                    // Defer layout until the focus traversal (including RecyclerView focus search)
                    // ends.
                    split.post(
                            () -> {
                                if (current()
                                        && tvLeftPanel == left
                                        && !tvLeftCollapsed
                                        && isFocusInside(right, a.getCurrentFocus()))
                                    collapseLeftPanel();
                            });
                };
        split.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        v.getViewTreeObserver()
                                .addOnGlobalFocusChangeListener(splitFocusCollapseSync);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        if (v.getViewTreeObserver().isAlive())
                            v.getViewTreeObserver()
                                    .removeOnGlobalFocusChangeListener(splitFocusCollapseSync);
                    }
                });
        if (split.isAttachedToWindow())
            split.getViewTreeObserver().addOnGlobalFocusChangeListener(splitFocusCollapseSync);
    }

    private void layoutPaneProgress(float progress) {
        splitProgress = progress;
        int offset = a.dp(tvExpandedLeftWidthDp) + a.dp(tvExpandedSplitGapDp);
        tvLeftPanel.setTranslationX(-offset * progress);
        tvRightPanel.setTranslationX(offset * (1f - progress));
    }

    private void applyTvPaneStateImmediate() {
        if (tvLeftPanel == null || tvRightPanel == null) return;
        tvLeftPanel.setDescendantFocusability(
                tvLeftCollapsed ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : leftFocusMode);
        tvLeftPanel.setImportantForAccessibility(
                tvLeftCollapsed
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        finishPaneMotion();
        if (tvTopHint != null) {
            tvTopHint.setText(
                    tvLeftCollapsed
                            ? "一直按左键 / 菜单键拉起搜索  ·  确认选择  ·  返回退出"
                            : "↑↓←→ 移动  ·  确认选择  ·  返回退出");
        }
    }

    private void finishPaneMotion() {
        if (splitMotion != null) {
            splitMotion.removeAllListeners();
            splitMotion.cancel();
            splitMotion = null;
        }
        if (tvLeftPanel == null || tvRightPanel == null) return;
        layoutPaneProgress(tvLeftCollapsed ? 1f : 0f);
        tvLeftPanel.setVisibility(tvLeftCollapsed ? View.GONE : View.VISIBLE);
        float width =
                tvLeftCollapsed
                        ? tvContentWidthDp
                        : tvContentWidthDp - tvExpandedLeftWidthDp - tvExpandedSplitGapDp;
        setPaneWidth(tvLeftCollapsed ? ViewGroup.LayoutParams.MATCH_PARENT : a.dp(width));
        recomputeTvPosterWallMetrics(width);
    }

    private void setPaneWidth(int width) {
        ViewGroup.LayoutParams lp = tvRightPanel.getLayoutParams();
        if (lp.width != width) {
            lp.width = width;
            tvRightPanel.setLayoutParams(lp);
        }
    }

    private void animatePanes() {
        if (splitMotion != null) {
            splitMotion.removeAllListeners();
            splitMotion.cancel();
            splitMotion = null;
        }
        tvLeftPanel.setVisibility(View.VISIBLE);
        tvLeftPanel.setDescendantFocusability(
                tvLeftCollapsed ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : leftFocusMode);
        tvLeftPanel.setImportantForAccessibility(
                tvLeftCollapsed
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        float target = tvLeftCollapsed ? 1f : 0f;
        if (a.reduced || !tvLeftPanel.isLaidOut() || target == splitProgress) {
            finishPaneMotion();
            return;
        }
        // The parent clips the sliding viewport. Measure the full wall only at the boundary,
        // so remote motion doesn't trigger RecyclerView layout and artwork binding every frame.
        setPaneWidth(ViewGroup.LayoutParams.MATCH_PARENT);
        splitMotion = android.animation.ValueAnimator.ofFloat(splitProgress, target);
        splitMotion.setDuration(Math.max(1L, Math.round(235f * Math.abs(target - splitProgress))));
        splitMotion.setInterpolator(
                new android.view.animation.PathInterpolator(.22f, .68f, .2f, 1f));
        splitMotion.addUpdateListener(v -> layoutPaneProgress((float) v.getAnimatedValue()));
        splitMotion.addListener(
                new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        splitMotion = null;
                        finishPaneMotion();
                    }
                });
        splitMotion.start();
    }

    private void collapseLeftPanel() {
        if (!a.isTvDevice() || tvLeftPanel == null || tvRightPanel == null) return;
        if (tvLeftCollapsed) return;
        if (imeActive && input != null) {
            finishSystemIme(false);
            hideSystemIme();
            input.setCursorVisible(false);
            input.setShowSoftInputOnFocus(false);
        }
        TvQrInputHelper.dismissActive();
        tvLeftCollapsed = true;
        animatePanes();
        if (tvTopHint != null) {
            tvTopHint.setText("一直按左键 / 菜单键拉起搜索  ·  确认选择  ·  返回退出");
        }
        showCollapseReminderBubble();
    }

    private void expandLeftPanel(boolean restoreFocus) {
        hideCollapseReminderBubble(false);
        if (!a.isTvDevice() || tvLeftPanel == null || tvRightPanel == null) return;
        if (tvLeftCollapsed) {
            tvLeftCollapsed = false;
            userMovedRightPaneFocus = false;
            animatePanes();
            if (tvTopHint != null) {
                tvTopHint.setText("↑↓←→ 移动  ·  确认选择  ·  返回退出");
            }
            if (filterScrollView != null) {
                filterScrollView.post(
                        () -> {
                            if (filterScrollView != null && sourceFilters != null) {
                                int maxScroll =
                                        Math.max(
                                                0,
                                                sourceFilters.getWidth()
                                                        - filterScrollView.getWidth());
                                if (filterScrollView.getScrollX() > maxScroll) {
                                    filterScrollView.scrollTo(maxScroll, 0);
                                }
                            }
                        });
            }
            if (suggestionScroll != null) {
                suggestionScroll.post(
                        () -> {
                            if (suggestionScroll != null && titleSuggestions != null) {
                                int maxScroll =
                                        Math.max(
                                                0,
                                                titleSuggestions.getWidth()
                                                        - suggestionScroll.getWidth());
                                if (suggestionScroll.getScrollX() > maxScroll) {
                                    suggestionScroll.scrollTo(maxScroll, 0);
                                }
                            }
                        });
            }
        }
        if (restoreFocus) {
            focusNewResults = false;
            focusLeftPanelTarget();
            final TvScrollView panel = tvLeftPanel;
            panel.post(
                    () -> {
                        if (current()
                                && !tvLeftCollapsed
                                && panel == tvLeftPanel
                                && !isFocusInside(panel, a.getCurrentFocus())) {
                            focusLeftPanelTarget();
                        }
                    });
        }
    }

    private void focusRightPaneForSearch() {
        if (!current()) return;
        if (focusSelectedResultsInternal()) return;
        if (submitted.isEmpty()
                && tvRecentContainer != null
                && tvRecentContainer.getVisibility() == View.VISIBLE) {
            View preferred = findFirstDiscoverCard(tvRecentContainer);
            if (preferred == null) preferred = findFirstFocusable(tvRecentContainer);
            if (preferred != null && preferred.requestFocus()) return;
        }
        Button tab = filterButtons.get(activeFilter);
        if (tab == null) tab = filterButtons.get("");
        if (tab != null && tab.isShown()) {
            suppressFilterFocusTrack = true;
            try {
                if (tab.requestFocus()) return;
            } finally {
                suppressFilterFocusTrack = false;
            }
        }
        if (groupScopeBtn != null && groupScopeBtn.isShown()) groupScopeBtn.requestFocus();
    }

    private boolean focusActiveFilterPill() {
        if (!current()) return false;
        Button tab = filterButtons.get(activeFilter);
        if (tab == null || !tab.isShown()) tab = filterButtons.get("");
        if (tab != null && tab.isShown()) {
            tab.requestFocus();
            scrollFilterPillIntoView(tab);
            return true;
        }
        return false;
    }

    private void scrollFilterPillIntoView(final Button tab) {
        if (filterScrollView == null || tab == null) return;
        filterScrollView.post(
                () -> {
                    if (filterScrollView == null || tab.getParent() == null) return;
                    int scrollW = filterScrollView.getWidth();
                    if (scrollW <= 0) return;
                    int targetX = Math.max(0, tab.getLeft() - (scrollW - tab.getWidth()) / 2);
                    filterScrollView.smoothScrollTo(targetX, 0);
                });
    }

    private void showCollapseReminderBubble() {
        if (!current() || !a.isTvDevice() || a.root == null) return;
        if (tvCollapseBubble == null) {
            TextView bubble = a.text("‹  已收起搜索框 · 一直按左键或按菜单键拉起", 13f, TEXT_PRIMARY);
            bubble.setTag("search-collapse-bubble");
            bubble.setTypeface(null, Typeface.BOLD);
            bubble.setSingleLine(true);
            bubble.setEllipsize(TextUtils.TruncateAt.END);
            bubble.setIncludeFontPadding(false);
            bubble.setFocusable(false);
            bubble.setClickable(false);
            if (android.os.Build.VERSION.SDK_INT >= 16) {
                bubble.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            }
            bubble.setPadding(a.dp(15), a.dp(8), a.dp(16), a.dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xeb161c26);
            bg.setCornerRadius(a.dp(18));
            bg.setStroke(Math.max(1, a.dp(1)), 0x36ffffff);
            bubble.setBackground(bg);
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                bubble.setElevation(a.dp(8));
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2);
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            lp.leftMargin = a.dp(26);
            lp.rightMargin = a.dp(26);
            lp.bottomMargin = a.dp(46);
            a.root.addView(bubble, lp);
            tvCollapseBubble = bubble;
        }
        if (pendingHideCollapseBubble != null) {
            a.ui.removeCallbacks(pendingHideCollapseBubble);
            pendingHideCollapseBubble = null;
        }
        tvCollapseBubble.animate().cancel();
        tvCollapseBubble.setVisibility(View.VISIBLE);
        tvCollapseBubble.bringToFront();
        if (a.reduced) {
            tvCollapseBubble.setAlpha(1f);
            tvCollapseBubble.setTranslationY(0f);
        } else {
            tvCollapseBubble.setAlpha(0f);
            tvCollapseBubble.setTranslationY(a.dp(8));
            tvCollapseBubble.animate().alpha(1f).translationY(0f).setDuration(180L).start();
        }
        pendingHideCollapseBubble =
                () -> {
                    pendingHideCollapseBubble = null;
                    hideCollapseReminderBubble(!a.reduced);
                };
        a.ui.postDelayed(pendingHideCollapseBubble, 4200L);
    }

    private void hideCollapseReminderBubble(boolean animate) {
        if (pendingHideCollapseBubble != null && a.ui != null) {
            a.ui.removeCallbacks(pendingHideCollapseBubble);
            pendingHideCollapseBubble = null;
        }
        final TextView bubble = tvCollapseBubble;
        if (bubble == null || bubble.getVisibility() != View.VISIBLE) return;
        bubble.animate().cancel();
        if (animate && !a.reduced) {
            bubble.animate()
                    .alpha(0f)
                    .translationY(a.dp(6))
                    .setDuration(180L)
                    .withEndAction(() -> bubble.setVisibility(View.GONE))
                    .start();
        } else {
            bubble.setAlpha(0f);
            bubble.setVisibility(View.GONE);
        }
    }

    private boolean focusRightFromLeft() {
        if (!current()) return false;
        View cur = a.getCurrentFocus();
        if (cur != null
                && tvLeftPanel != null
                && isFocusInside(tvLeftPanel, cur)
                && cur.getTag() instanceof String) {
            lastLeftFocusTag = (String) cur.getTag();
        }
        boolean moved = false;
        suppressGlobalCollapseSync = true;
        try {
            if (!submitted.isEmpty()) {
                if (focusSelectedResultsInternal()) {
                    moved = true;
                }
                if (!moved) {
                    Button tab = filterButtons.get(activeFilter);
                    if (tab == null) tab = filterButtons.get("");
                    if (tab != null && tab.isShown() && tab.requestFocus()) {
                        moved = true;
                    }
                }
                if (!moved
                        && suggestionScroll != null
                        && suggestionScroll.isShown()
                        && titleSuggestions != null) {
                    View first = findFirstFocusable(titleSuggestions);
                    if (first != null && first.requestFocus()) {
                        moved = true;
                    }
                }
                if (!moved && tvStateContainer != null && tvStateContainer.isShown()) {
                    View target = findFirstFocusable(tvStateContainer);
                    if (target != null && target.requestFocus()) {
                        moved = true;
                    }
                }
            } else {
                if (showingTvLiveSuggestions
                        && tvRecentContainer != null
                        && tvRecentContainer.isShown()) {
                    View target = findFirstDiscoverCard(tvRecentContainer);
                    if (target == null) target = findFirstFocusable(tvRecentContainer);
                    if (target != null && target.requestFocus()) {
                        moved = true;
                    }
                }
                if (!moved
                        && suggestionScroll != null
                        && suggestionScroll.isShown()
                        && titleSuggestions != null) {
                    View first = findFirstFocusable(titleSuggestions);
                    if (first != null && first.requestFocus()) {
                        moved = true;
                    }
                }
                if (!moved && tvRecentContainer != null && tvRecentContainer.isShown()) {
                    View target = findFirstDiscoverCard(tvRecentContainer);
                    if (target == null) target = findFirstFocusable(tvRecentContainer);
                    if (target != null && target.requestFocus()) {
                        moved = true;
                    }
                }
            }
            if (!moved && groupScopeBtn != null && groupScopeBtn.isShown()) {
                moved = groupScopeBtn.requestFocus();
            }
            if (!moved && tvRightPanel != null) {
                View anyRight = findFirstFocusable(tvRightPanel);
                if (anyRight != null && anyRight.requestFocus()) {
                    moved = true;
                }
            }
        } finally {
            suppressGlobalCollapseSync = false;
        }
        if (moved && a.isTvDevice() && !tvLeftCollapsed) {
            collapseLeftPanel();
            final LinearLayout rightPane = tvRightPanel;
            if (rightPane != null) {
                rightPane.post(
                        () -> {
                            if (current()
                                    && tvRightPanel == rightPane
                                    && !isFocusInside(rightPane, a.getCurrentFocus())) {
                                focusRightPaneForSearch();
                            }
                        });
            }
        }
        return moved;
    }

    private static View findFirstDiscoverCard(View root) {
        if (root == null || root.getVisibility() != View.VISIBLE) return null;
        if (root.isFocusable() && root.getTag() instanceof String) {
            String t = (String) root.getTag();
            if (t.startsWith("search-suggest-item:")
                    || t.startsWith("search-suggest-direct:")
                    || t.startsWith("search-history:")
                    || t.startsWith("search-hot:")) {
                return root;
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findFirstDiscoverCard(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean focusLeftPanelTarget() {
        if (!current() || a.root == null) return false;
        if (lastLeftFocusTag != null && !lastLeftFocusTag.isEmpty()) {
            View v = a.root.findViewWithTag(lastLeftFocusTag);
            if (v != null && v.isShown() && v.isFocusable()) {
                v.requestFocus();
                return true;
            }
        }
        if (input != null && input.isShown()) {
            input.requestFocus();
            return true;
        }
        return false;
    }

    private boolean restoreLeftFocus() {
        if (!current() || a.root == null) return false;
        if (a.isTvDevice() && tvLeftCollapsed) {
            expandLeftPanel(true);
            return true;
        }
        return focusLeftPanelTarget();
    }

    private static View findFirstFocusable(View root) {
        if (root == null || root.getVisibility() != View.VISIBLE) return null;
        if (root.isFocusable()) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findFirstFocusable(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    boolean contextMatches() {
        return pageContext != null
                && pageContext.matches(a.config, a.privateMode, a.engineEpoch)
                && (searchMultiSourceRev == 0L || searchMultiSourceRev == a.multiSourceRevision());
    }

    boolean current() {
        return !closed
                && !a.isFinishing()
                && !a.switchingPrivacy
                && pageTicket == a.generation
                && contextMatches();
    }

    static void trimMemory(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            cache = null;
        }
    }

    static void invalidateContext(MainActivity activity) {
        TvSearchContext.revokeAll();
        cache = null;
        clearDepotSearchCache();
        activity.ui.removeCallbacks(activity.learnPendingTitles);
        activity.pendingTitles.clear();
        if (activity.searchScreen != null) activity.searchScreen.discardContext();
    }

    /**
     * Live-refreshes custom search group state without revoking or discarding an open {@link
     * GlobalSearchScreen}, so creating/editing search groups from inside Search or via the QR
     * remote console immediately updates the active group pill and keeps the page interactive.
     */
    static void onSearchGroupsChanged(MainActivity activity) {
        cache = null;
        TvDetailHost.onSearchGroupsChanged(activity);
        if (activity == null || activity.searchScreen == null) return;
        GlobalSearchScreen screen = activity.searchScreen;
        String nextScope = TvSearchGroupStore.activeScope(activity);
        screen.scopedSingleSite = null;
        screen.activeSearchGroup = nextScope == null ? "" : nextScope;
        if (!screen.current()) {
            // Clear stale results on retained back-stacked screen so returning re-evaluates scope.
            screen.results.clear();
            screen.searchSites.clear();
            screen.resultConfig = null;
            return;
        }
        List<Cms.Site> available = screen.collectAvailableSearchSites();
        screen.refreshGroupScopeButton(available);
        if (!screen.submitted.isEmpty()) {
            screen.executeSubmitSearch(
                    screen.submitted,
                    false,
                    "",
                    false,
                    activity.multiSourceRevision(),
                    ++screen.searchSerial,
                    available);
        }
    }

    private void deferPendingPhoneticLearn() {
        if (a.isTvDevice() && a.ui != null && !a.pendingTitles.isEmpty()) {
            a.ui.removeCallbacks(a.learnPendingTitles);
            a.ui.postDelayed(a.learnPendingTitles, 3000L);
        }
    }

    private void learnSearchTitlesDeferred(List<Cms.Video> videos) {
        if (videos == null || videos.isEmpty()) return;
        a.learnTitles(videos);
        deferPendingPhoneticLearn();
    }

    private void discardContext() {
        close();
        retainedRoot = null;
        retainedBody = null;
        tvCollapseBubble = null;
        tvLeftCollapsed = false;
        searchMultiSourceRev = 0L;
        contextDiscarded = true;
        submitted = edited = activeFilter = "";
        keyboard = null;
        imeDraft.clear();
        if (input != null) input.setText("");
        if (composition != null) composition.setText("");
        if (tvResultAdapter != null) tvResultAdapter.clearAll();
        if (resultBody != null && !a.isTvDevice()) resultBody.removeAllViews();
        if (sourceFilters != null) sourceFilters.removeAllViews();
        sourcePicker = null;
        pinnedSource = "";
        syncFilterBarVisibility(false);
        results.clear();
        searchSites.clear();
        sourceScroll.clear();
        sourceLimits.clear();
        sourceScrollPos.clear();
        sourceScrollOffset.clear();
        sourceFocus.clear();
        filterButtons.clear();
        filterBgs.clear();
        filterSprings.clear();
        filterNames.clear();
        renderedFilterLabels.clear();
        renderedFilterStates.clear();
        globalBudgetCapped = false;
        cacheDirty = false;
        shownLimit = 24;
        savedResultScroll = 0;
        savedRecyclerPos = 0;
        savedRecyclerOffset = 0;
    }

    private void cacheResults() {
        if (shouldCacheSearchSnapshot(
                contextMatches(),
                a.privateMode,
                submitted,
                results.size(),
                searchSites.size(),
                finished,
                matched,
                busy)) {
            cache = new Snapshot(this);
            cacheDirty = false;
            lastCacheSnapshotMs = android.os.SystemClock.elapsedRealtime();
        }
    }

    private void maybeCacheResults(boolean force) {
        if (!shouldCacheSearchSnapshot(
                contextMatches(),
                a.privateMode,
                submitted,
                results.size(),
                searchSites.size(),
                finished,
                matched,
                busy)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (force
                || (cacheDirty
                        && (lastCacheSnapshotMs == 0L || now - lastCacheSnapshotMs >= 1500L))) {
            cacheResults();
        }
    }

    int retainedVideoCount() {
        int count = 0;
        for (SourceResult r : results.values()) {
            if (r != null && r.videos != null) count += r.videos.size();
        }
        return count;
    }

    private void recount() {
        finished = results.size();
        failed = timedOut = busy = matched = 0;
        for (SourceResult result : results.values()) {
            if (result.outcome == SearchCoordinator.Outcome.RESULT
                    && result.videos != null
                    && !result.videos.isEmpty()) matched++;
            if (result.outcome == SearchCoordinator.Outcome.FAILED) failed++;
            if (result.outcome == SearchCoordinator.Outcome.TIMEOUT) timedOut++;
            if (result.outcome == SearchCoordinator.Outcome.BUSY) busy++;
        }
    }

    void modeButton(LinearLayout row, String title, PinyinKeyboardModel.Mode mode) {
        modeButton(row, title, mode, 0);
    }

    void modeButton(LinearLayout row, String title, PinyinKeyboardModel.Mode mode, int fixedW) {
        final String tag = "search-mode:" + mode.name();
        if (a.isTvDevice()) {
            final Button b = new Button(a);
            b.setText(title);
            b.setTag(tag);
            b.setContentDescription("键盘类型 " + title);
            b.setAllCaps(false);
            b.setGravity(Gravity.CENTER);
            b.setIncludeFontPadding(false);
            b.setStateListAnimator(null);
            b.setOutlineProvider(null);
            b.setSingleLine(true);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setTextSize(11.5f);
            b.setPadding(a.dp(4), 0, a.dp(4), 0);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(a.dp(7));
            b.setBackground(bg);
            UiCompat.setDefaultFocusHighlightEnabled(b, false);
            b.setFocusable(true);
            b.setFocusableInTouchMode(true);
            b.setOnClickListener(
                    v -> {
                        if (!current()) return;
                        if (imeDraft.composing()) {
                            a.toast("输入法文字尚未确认，请双击输入框继续或取消");
                            return;
                        }
                        // Anchor focus before replacing a focused grid key (including pointer
                        // activation).
                        b.requestFocus();
                        lastTypingInputMs = android.os.SystemClock.uptimeMillis();
                        keyboard.mode(mode);
                        candidatePage = 0;
                        rebuildKeys();
                        changed();
                    });
            final FocusMotion.SpringHandle modeSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            b,
                            1.04f,
                            p -> {
                                boolean selected = keyboard != null && keyboard.mode() == mode;
                                int baseFill = selected ? BG_KEY_SELECTED : 0x16ffffff;
                                int baseText = selected ? TEXT_PRIMARY : TEXT_MUTED;
                                bg.setColor(FocusMotion.lerpColor(baseFill, TvV17Theme.FOCUS, p));
                                bg.setStroke(0, Color.TRANSPARENT);
                                b.setTextColor(FocusMotion.lerpColor(baseText, TEXT_ON_LIGHT, p));
                            });
            b.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) lastLeftFocusTag = tag;
                        boolean selected = keyboard != null && keyboard.mode() == mode;
                        b.setSelected(selected);
                        b.setTypeface(null, selected || focused ? Typeface.BOLD : Typeface.NORMAL);
                        modeSpring.setFocused(focused);
                    });
            b.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                                int step = keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
                                View neighbor = row.getChildAt(row.indexOfChild(v) + step);
                                if (neighbor != null && neighbor.isFocusable())
                                    neighbor.requestFocus();
                            }
                            return true;
                        }
                        return physicalKey(keyCode, event);
                    });
            int modeBtnH =
                    tvLeftMetrics != null
                            ? a.dp(Math.max(22, tvLeftMetrics.kbdModeRowHDp - 2))
                            : a.dp(26);
            LinearLayout.LayoutParams lp =
                    fixedW > 0
                            ? new LinearLayout.LayoutParams(fixedW, modeBtnH)
                            : new LinearLayout.LayoutParams(0, modeBtnH, 1f);
            lp.setMargins(a.dp(3), a.dp(1), a.dp(3), a.dp(1));
            row.addView(b, lp);
            modeButtons.put(mode, b);
            modeButtonBgs.put(mode, bg);
            modeButtonSprings.put(mode, modeSpring);
            styleKeyboardModeButton(b, mode, false);
            return;
        }
        Button b =
                keyButtonFixedWidth(
                        row,
                        title,
                        tag,
                        () -> {
                            keyboard.mode(mode);
                            candidatePage = 0;
                            rebuildKeys();
                            changed();
                        },
                        1,
                        fixedW);
        modeButtons.put(mode, b);
    }

    private void styleKeyboardModeButton(Button b, PinyinKeyboardModel.Mode mode, boolean focused) {
        if (b == null || keyboard == null) return;
        boolean selected = keyboard.mode() == mode;
        b.setSelected(selected);
        b.setTypeface(null, selected || focused ? Typeface.BOLD : Typeface.NORMAL);
        FocusMotion.SpringHandle sh = modeButtonSprings.get(mode);
        if (sh != null) {
            if (sh.focused != focused) sh.setFocused(focused);
            else sh.refresh();
            return;
        }
        GradientDrawable bg = modeButtonBgs.get(mode);
        if (bg != null) {
            if (focused) {
                bg.setColor(TvV17Theme.FOCUS);
            } else if (selected) {
                bg.setColor(BG_KEY_SELECTED);
            } else {
                bg.setColor(0x16ffffff);
            }
            bg.setStroke(0, Color.TRANSPARENT);
        }
        b.setTextColor(focused ? TEXT_ON_LIGHT : (selected ? TEXT_PRIMARY : TEXT_MUTED));
    }

    Button keyButton(LinearLayout row, String label, String tag, Runnable action, float weight) {
        return keyButtonFixedWidth(row, label, tag, action, weight, 0);
    }

    Button keyButtonFixedWidth(
            LinearLayout row, String label, String tag, Runnable action, float weight, int fixedW) {
        return keyButtonFixedWidth(row, label, tag, action, weight, fixedW, false);
    }

    Button keyButtonFixedWidth(
            LinearLayout row,
            String label,
            final String tag,
            final Runnable action,
            float weight,
            int fixedW,
            final boolean gridKey) {
        final Button b;
        if (a.isTvDevice()) {
            b = new Button(a);
            b.setText(label);
            b.setTag(tag);
            b.setAllCaps(false);
            b.setGravity(Gravity.CENTER);
            b.setIncludeFontPadding(false);
            b.setStateListAnimator(null);
            b.setOutlineProvider(null);
            b.setSingleLine(true);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setTextSize(tag.startsWith("search-key:") ? 16f : 13.5f);
            b.setTextColor(TEXT_PRIMARY);
            b.setPadding(a.dp(2), 0, a.dp(2), 0);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                b.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
                b.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
            }
            final GradientDrawable keyBg = new GradientDrawable();
            keyBg.setColor(BG_KEY);
            keyBg.setCornerRadius(a.dp(9));
            b.setBackground(keyBg);
            UiCompat.setDefaultFocusHighlightEnabled(b, false);
            b.setFocusable(true);
            b.setFocusableInTouchMode(true);
            b.setOnClickListener(
                    v -> {
                        if (!current()) return;
                        if ("search-clear".equals(tag)) imeDraft.clear();
                        if (imeDraft.composing()) {
                            a.toast("输入法文字尚未确认，请双击输入框继续或取消");
                            return;
                        }
                        action.run();
                    });
            final FocusMotion.SpringHandle keySpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            b,
                            1.06f,
                            p -> {
                                keyBg.setColor(FocusMotion.lerpColor(BG_KEY, 0xfff5f5f7, p));
                                b.setTextColor(
                                        FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                            });
            b.setOnFocusChangeListener(
                    (v, focus) -> {
                        if (focus) lastLeftFocusTag = tag;
                        keySpring.setFocused(focus);
                    });
            b.setOnKeyListener(
                    (v, key, event) -> {
                        if (gridKey
                                && (key == KeyEvent.KEYCODE_DPAD_LEFT
                                        || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                            // A final partial row also has placeholder views. Stay on its
                            // last real key when a remote repeats RIGHT at the boundary.
                            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                                int step = key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
                                View neighbor = row.getChildAt(row.indexOfChild(v) + step);
                                if (neighbor != null && neighbor.isFocusable())
                                    neighbor.requestFocus();
                            }
                            return true;
                        }
                        return physicalKey(key, event);
                    });
        } else {
            b =
                    a.button(
                            label,
                            tag,
                            () -> {
                                if (!current()) return;
                                if ("search-clear".equals(tag)) imeDraft.clear();
                                if (imeDraft.composing()) {
                                    a.toast("输入法文字尚未确认，请双击输入框继续或取消");
                                    return;
                                }
                                action.run();
                            });
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setTextSize(14);
            b.setPadding(a.dp(2), 0, a.dp(2), 0);
            b.setBackground(a.bg(0xff29292e, 7));
            b.setOnFocusChangeListener(
                    (v, focus) -> {
                        FocusMotion.style(
                                a,
                                b,
                                focus,
                                0xff29292e,
                                MainActivity.WHITE,
                                7,
                                MainActivity.WHITE,
                                MainActivity.DARK,
                                false,
                                1.08f);
                    });
            b.setOnKeyListener((v, key, event) -> physicalKey(key, event));
        }
        int keyHeightPx =
                (a.isTvDevice() && tvLeftMetrics != null)
                        ? a.dp(tvLeftMetrics.keyHeightDp)
                        : (a.isTvDevice() ? a.dp(34) : a.dp(28));
        int keyMarginHPx =
                (a.isTvDevice() && tvLeftMetrics != null)
                        ? a.dp(tvLeftMetrics.keyMarginHDp)
                        : a.dp(2);
        int keyMarginVPx =
                (a.isTvDevice() && tvLeftMetrics != null)
                        ? a.dp(tvLeftMetrics.keyMarginVDp)
                        : a.dp(1.5f);
        LinearLayout.LayoutParams size =
                (fixedW > 0)
                        ? new LinearLayout.LayoutParams(fixedW, keyHeightPx)
                        : new LinearLayout.LayoutParams(0, keyHeightPx, weight);
        size.setMargins(keyMarginHPx, keyMarginVPx, keyMarginHPx, keyMarginVPx);
        row.addView(b, size);
        return b;
    }

    void rebuildKeys() {
        keys.removeAllViews();
        String characters =
                keyboard.mode() == PinyinKeyboardModel.Mode.NUMBERS
                        ? "1234567890-_:.,!?@#&/"
                        : keyboard.mode() == PinyinKeyboardModel.Mode.LETTERS
                                ? "abcdefghijklmnopqrstuvwxyz"
                                : "abcdefghijklmnopqrstuvwxyz'";
        boolean tvGrid = a.isTvDevice() && tvLeftMetrics != null;
        int keyHeightPx =
                tvGrid ? a.dp(tvLeftMetrics.keyHeightDp) : (a.isTvDevice() ? a.dp(34) : a.dp(28));
        int keyMarginHPx = tvGrid ? a.dp(tvLeftMetrics.keyMarginHDp) : a.dp(2);
        int keyMarginVPx = tvGrid ? a.dp(tvLeftMetrics.keyMarginVDp) : a.dp(1.5f);
        final int keyColumns = 6;
        int totalRows = (characters.length() + keyColumns - 1) / keyColumns;
        if (tvGrid) totalRows = Math.max(tvLeftMetrics.keyRows, totalRows);
        int fixedKeyW =
                (!tvGrid && a.isTvDevice() && tvLeftInnerWidthPx > 0)
                        ? Math.max(
                                a.dp(28), (tvLeftInnerWidthPx - a.dp(4) * keyColumns) / keyColumns)
                        : 0;
        for (int rowIdx = 0; rowIdx < totalRows; rowIdx++) {
            int start = rowIdx * keyColumns;
            LinearLayout row = a.row();
            row.setClipChildren(false);
            row.setClipToPadding(false);
            keys.addView(row);
            for (int column = 0; column < keyColumns; column++) {
                int index = start + column;
                if (index >= characters.length()) {
                    LinearLayout.LayoutParams blankLp =
                            fixedKeyW > 0
                                    ? new LinearLayout.LayoutParams(fixedKeyW, keyHeightPx)
                                    : new LinearLayout.LayoutParams(0, keyHeightPx, 1f);
                    blankLp.setMargins(keyMarginHPx, keyMarginVPx, keyMarginHPx, keyMarginVPx);
                    row.addView(new View(a), blankLp);
                    continue;
                }
                final String letter = characters.substring(index, index + 1);
                keyButtonFixedWidth(
                        row,
                        letter.toUpperCase(Locale.ROOT),
                        "search-key:" + letter,
                        () -> {
                            lastTypingInputMs = android.os.SystemClock.uptimeMillis();
                            keyboard.input(letter);
                            changed();
                        },
                        1,
                        fixedKeyW,
                        true);
            }
            if (a.isTvDevice()) {
                View prevKey = null;
                for (int i = 0; i < row.getChildCount(); i++) {
                    View child = row.getChildAt(i);
                    if (!child.isFocusable()) continue;
                    if (child.getId() == View.NO_ID) child.setId(View.generateViewId());
                    if (prevKey != null) {
                        prevKey.setNextFocusRightId(child.getId());
                        child.setNextFocusLeftId(prevKey.getId());
                    }
                    prevKey = child;
                }
                if (prevKey != null) {
                    prevKey.setNextFocusRightId(View.NO_ID);
                }
            }
        }
        for (Map.Entry<PinyinKeyboardModel.Mode, Button> entry : modeButtons.entrySet()) {
            if (a.isTvDevice()) {
                entry.getValue().setText(modeLabel(entry.getKey()));
                styleKeyboardModeButton(
                        entry.getValue(), entry.getKey(), entry.getValue().hasFocus());
            } else {
                entry.getValue()
                        .setText(
                                (entry.getKey() == keyboard.mode() ? "● " : "")
                                        + modeLabel(entry.getKey()));
            }
        }
    }

    String modeLabel(PinyinKeyboardModel.Mode mode) {
        return mode == PinyinKeyboardModel.Mode.PINYIN
                ? "拼音"
                : mode == PinyinKeyboardModel.Mode.LETTERS ? "字母" : (a.isTvDevice() ? "123" : "数字");
    }

    void handleInputClick() {
        if (!current()) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (TvV17SearchInput.isRemoteDoubleClick(lastInputClickMs, now)) {
            lastInputClickMs = 0L;
            if (pendingInputClick != null) {
                a.ui.removeCallbacks(pendingInputClick);
                pendingInputClick = null;
            }
            openSystemIme();
            return;
        }
        lastInputClickMs = now;
        if (pendingInputClick != null) a.ui.removeCallbacks(pendingInputClick);
        pendingInputClick =
                () -> {
                    pendingInputClick = null;
                    lastInputClickMs = 0L;
                };
        a.ui.postDelayed(pendingInputClick, TvV17SearchInput.REMOTE_DOUBLE_CLICK_MS + 1);
    }

    static int safeSelectionIndex(int requested, int textLength) {
        if (textLength <= 0) return 0;
        return Math.max(0, Math.min(textLength, requested));
    }

    static int computeEffectiveSearchThreads(
            int requestedThreads, boolean tvDevice, boolean lowRamTv) {
        int clamped = Math.max(2, Math.min(8, requestedThreads));
        if (tvDevice && lowRamTv) {
            return Math.min(clamped, 3);
        }
        return clamped;
    }

    /**
     * Runtime TV concurrency budget based on actual physical RAM so 2GB+ TVs (whose Android
     * memoryClass is 256MB) run 6-8 search workers instead of being throttled to 3.
     */
    static int computeRuntimeSearchThreads(
            MainActivity a, int requestedThreads, boolean tvDevice, boolean lowRamTv) {
        int clamped = Math.max(2, Math.min(8, requestedThreads));
        if (!tvDevice || !lowRamTv) return clamped;
        if (a != null) {
            try {
                android.app.ActivityManager am =
                        (android.app.ActivityManager)
                                a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
                if (am != null && !am.isLowRamDevice()) {
                    android.app.ActivityManager.MemoryInfo mi =
                            new android.app.ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    if (mi.totalMem >= 3L * 1024L * 1024L * 1024L) {
                        return clamped;
                    }
                    if (mi.totalMem >= 1536L * 1024L * 1024L) {
                        return Math.min(clamped, 6);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return computeEffectiveSearchThreads(requestedThreads, tvDevice, true);
    }

    /**
     * Deduplicates identical spider routes across merged multi-subscription configs (different
     * {@code ::8hex} stable keys pointing to the exact same {@code (type, api, primaryJar, ext)}).
     */
    static List<Cms.Site> deduplicateSearchSites(Cms.Config config, List<Cms.Site> sites) {
        if (sites == null || sites.size() <= 1) {
            return sites == null ? Collections.emptyList() : new ArrayList<>(sites);
        }
        List<Cms.Site> out = new ArrayList<>(sites.size());
        Set<String> seen = new HashSet<>(sites.size() * 2);
        for (Cms.Site site : sites) {
            if (site == null) continue;
            String api = site.api == null ? "" : site.api.trim();
            String sig;
            if (api.isEmpty()) {
                sig = "key:" + (site.key == null ? "" : site.key);
            } else if (site.supported() || HttpT4Engine.eligible(site)) {
                // HTTP JSON/XML CMS & T4 endpoints never use spider JARs; collapse identical
                // API URLs merged from multiple sub-depots.
                sig = "http|" + site.type + "|" + api;
            } else {
                String jar =
                        config != null
                                ? site.primaryJar(config)
                                : (site.jar == null ? "" : site.jar.trim());
                String ext = site.extSignature();
                sig = site.type + "|" + api + "|" + jar + "|" + ext;
            }
            if (seen.add(sig)) {
                out.add(site);
            }
        }
        return out;
    }

    /**
     * Pre-orders search candidates into fast-first tiers (warm engines -> native HTTP/Emby/Alist ->
     * high-value cloud/4K spiders -> remaining cold spiders). Because {@link
     * TvSourceCheck#prioritizeSearch} uses stable sort, known-fast/hit sites still win while
     * unknown cold sites no longer let dead secondary-depot spiders starve early results.
     */
    static List<Cms.Site> tierColdSearchSites(MainActivity a, List<Cms.Site> sites) {
        if (sites == null || sites.size() <= 1) {
            return sites == null ? Collections.emptyList() : new ArrayList<>(sites);
        }
        List<Cms.Site> warm = new ArrayList<>();
        List<Cms.Site> fastHttp = new ArrayList<>();
        List<Cms.Site> cloudSpiders = new ArrayList<>();
        List<Cms.Site> others = new ArrayList<>();
        for (Cms.Site site : sites) {
            if (site == null) continue;
            if (a != null && a.engines != null && a.engines.containsKey(site.key)) {
                warm.add(site);
            } else if (PanSearchHub.isManagedSite(site)
                    || site.supported()
                    || HttpT4Engine.eligible(site)
                    || (site.api != null
                            && (site.api.startsWith("emby://")
                                    || site.api.startsWith("alist://")
                                    || site.api.startsWith("catpaw://")))) {
                fastHttp.add(site);
            } else if (site.isNetdiskSite()) {
                cloudSpiders.add(site);
            } else {
                others.add(site);
            }
        }
        List<Cms.Site> ordered = new ArrayList<>(sites.size());
        ordered.addAll(warm);
        ordered.addAll(fastHttp);
        ordered.addAll(cloudSpiders);
        ordered.addAll(others);
        return ordered;
    }

    static boolean isLowRamMemoryClass(boolean lowRamFlag, int memoryClassMb, long maxHeapBytes) {
        if (lowRamFlag) return true;
        if (memoryClassMb > 0 && memoryClassMb <= 256) return true;
        return maxHeapBytes > 0L && maxHeapBytes <= 256L * 1024L * 1024L;
    }

    private boolean isLowRamTv() {
        if (lowRamTvCached != null) return lowRamTvCached.booleanValue();
        boolean result = TvMemoryBudget.current(a).isLowRamTv();
        lowRamTvCached = result;
        return result;
    }

    void openSystemIme() {
        if (!current() || input == null || keyboard == null || imeActive) return;
        final EditText target = input;
        if (!target.hasWindowFocus() || (!target.hasFocus() && !target.requestFocus())) return;
        imeActive = true;
        imeSoftInputConfirmed = false;
        imeNudgePosted = false;
        imeNudgeCount = 0;
        final int generation = ++imeShowGeneration;
        imeDraft.open(keyboard);
        syncingInput = true;
        String currentText = imeDraft.text == null ? "" : imeDraft.text;
        android.text.Editable existingText = input.getText();
        if (!currentText.equals(existingText == null ? "" : existingText.toString())) {
            input.setText(currentText);
        }
        int actualLen = input.getText() == null ? 0 : input.getText().length();
        try {
            input.setSelection(safeSelectionIndex(imeDraft.selection, actualLen));
        } catch (Exception ignored) {
        }
        if (imeDraft.composing() && imeDraft.start >= 0 && imeDraft.end <= actualLen) {
            try {
                android.view.inputmethod.InputConnection connection =
                        input.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                if (connection != null) {
                    connection.setComposingRegion(imeDraft.start, imeDraft.end);
                }
            } catch (Exception ignored) {
            }
        }
        syncingInput = false;
        target.setCursorVisible(true);
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                        a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (imm == null) {
            fallBackToSearchKeyboard();
            return;
        }
        // Refresh Android's cached editor connection only after explicit activation.
        // Never make the window's default state visible or force the keyboard globally.
        imm.restartInput(target);
        if (imm.showSoftInput(target, 0)) {
            imeSoftInputConfirmed = true;
        } else {
            scheduleImeShowRetry(target, imm, generation, 0);
        }
        if (composition != null) composition.setText("电视输入法 · 可直接输入中文或拼音");
        syncTvPinyinBarVisibility();
    }

    private void scheduleImeShowRetry(
            final EditText target,
            final android.view.inputmethod.InputMethodManager imm,
            final int generation,
            final int step) {
        int delayMs = IME_RETRY_DELAYS_MS[Math.min(step, IME_RETRY_DELAYS_MS.length - 1)];
        a.ui.postDelayed(
                () -> {
                    if (!current()
                            || !imeActive
                            || imeSoftInputConfirmed
                            || generation != imeShowGeneration
                            || input != target
                            || !target.hasFocus()
                            || !target.hasWindowFocus()) return;
                    if (imm.showSoftInput(target, 0)) {
                        imeSoftInputConfirmed = true;
                        return;
                    }
                    if (step + 1 < IME_RETRY_DELAYS_MS.length) {
                        scheduleImeShowRetry(target, imm, generation, step + 1);
                    } else {
                        fallBackToSearchKeyboard();
                    }
                },
                delayMs);
    }

    private void fallBackToSearchKeyboard() {
        finishSystemIme(false);
        hideSystemIme();
        View first = a.root.findViewWithTag("search-key:a");
        if (first != null) first.requestFocus();
        a.toast("系统输入法未打开，可用页面键盘输入");
    }

    void suspendForIme() {
        cancelSuggestions();
        if (pendingSearch != null) {
            a.ui.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        searchSerial++;
        cancelWork();
        edited = "";
        status.setText("输入法正在组词，确认后搜索");
        resultBody.setVisibility(View.INVISIBLE);
    }

    void readImeDraft() {
        if (!imeActive || keyboard == null || input == null || !contextMatches()) return;
        android.text.Editable value = input.getText();
        if (value == null) return;
        imeDraft.update(
                value.toString(),
                android.view.inputmethod.BaseInputConnection.getComposingSpanStart(value),
                android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(value),
                input.getSelectionEnd(),
                keyboard);
    }

    void captureImeUpdate() {
        if (!current() || !imeActive || syncingInput || imeConnectionDepth != 0) return;
        if (pendingImeRead != null) {
            a.ui.removeCallbacks(pendingImeRead);
            pendingImeRead = null;
        }
        PinyinKeyboardModel.Snapshot previous = keyboard.snapshot();
        readImeDraft();
        if (imeDraft.composing()) suspendForIme();
        else updateAfterImeInput(!TvSearchImeState.sameKeyboard(previous, keyboard.snapshot()));
    }

    void finishSystemIme(boolean commit) {
        if (!imeActive || keyboard == null) return;
        readImeDraft();
        imeActive = false;
        imeSoftInputConfirmed = false;
        boolean resetCandidates = commit || imeDraft.keyboardChanged(keyboard);
        if (commit) imeDraft.commit(keyboard);
        else imeDraft.close(keyboard);
        if (imeDraft.composing()) {
            suspendForIme();
            return;
        }
        changed(resetCandidates);
    }

    void hideSystemIme() {
        ++imeShowGeneration; // Invalidate a retry from a previous activation or page.
        if (input == null) return;
        input.setCursorVisible(false);
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
                if (input.hasFocus()) imm.restartInput(input);
            }
        } catch (Exception ignored) {
        }
    }

    boolean physicalKey(int key, KeyEvent event) {
        if (!current()) return false;
        if (!imeActive && imeDraft.composing()) return false;
        if (imeActive && a.getCurrentFocus() == input) {
            if (key == KeyEvent.KEYCODE_SEARCH && event.getAction() == KeyEvent.ACTION_DOWN) {
                finishSystemIme(true);
                hideSystemIme();
                submit();
                return true;
            }
            return false;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (key == KeyEvent.KEYCODE_DEL) {
            lastTypingInputMs = android.os.SystemClock.uptimeMillis();
            keyboard.backspace();
            changed();
            return true;
        }
        if (key == KeyEvent.KEYCODE_SPACE) {
            lastTypingInputMs = android.os.SystemClock.uptimeMillis();
            keyboard.space();
            changed();
            return true;
        }
        if (key == KeyEvent.KEYCODE_SEARCH) {
            if (keyboard != null
                    && TvSearchMatcher.isBlankQuery(keyboard.query())
                    && MainActivity.isVoiceRecognitionAvailable(a)) {
                triggerVoiceSearch();
            } else {
                submit();
            }
            return true;
        }
        int unicode = event.getUnicodeChar();
        if (unicode >= 32
                && unicode < 127
                && key != KeyEvent.KEYCODE_DPAD_CENTER
                && key != KeyEvent.KEYCODE_ENTER) {
            lastTypingInputMs = android.os.SystemClock.uptimeMillis();
            keyboard.input(String.valueOf((char) unicode).toLowerCase(Locale.ROOT));
            changed();
            return true;
        }
        return false;
    }

    private void syncInputForRestoredState(int restoredCandidatePage) {
        if (!current() || input == null || keyboard == null) return;
        String display =
                imeDraft.composing()
                        ? imeDraft.text
                        : keyboard.query().isEmpty()
                                ? ""
                                : keyboard.committed()
                                        + (keyboard.composition().isEmpty()
                                                ? ""
                                                : "  " + keyboard.composition());
        syncingInput = true;
        android.text.Editable currentInput = input.getText();
        if (!display.equals(currentInput == null ? "" : currentInput.toString())) {
            input.setText(display);
            int actualLen = input.getText() == null ? 0 : input.getText().length();
            try {
                input.setSelection(safeSelectionIndex(display.length(), actualLen));
            } catch (Exception ignored) {
            }
        }
        syncingInput = false;
        syncSearchInputEllipsize();
        if (composition != null) {
            resultBody.setVisibility(View.VISIBLE);
            composition.setText(
                    keyboard.composition().isEmpty()
                            ? (keyboard.mode() == PinyinKeyboardModel.Mode.PINYIN
                                    ? "输入拼音选候选字 · 双击输入框调系统输入法"
                                    : "直接输入字母、数字或符号 · 双击调系统输入法")
                            : "拼音  " + keyboard.composition());
            syncTvPinyinBarVisibility();
            candidatePage = Math.max(0, restoredCandidatePage);
            renderCandidates();
            updateTitleSuggestions(true);
        }
    }

    void changed() {
        changed(true);
    }

    void changed(boolean resetCandidates) {
        if (!current() || input == null || keyboard == null) return;
        String display =
                imeDraft.composing()
                        ? imeDraft.text
                        : keyboard.query().isEmpty()
                                ? ""
                                : keyboard.committed()
                                        + (keyboard.composition().isEmpty()
                                                ? ""
                                                : "  " + keyboard.composition());
        syncingInput = true;
        android.text.Editable currentInput = input.getText();
        if (!display.equals(currentInput == null ? "" : currentInput.toString())) {
            input.setText(display);
            int actualLen = input.getText() == null ? 0 : input.getText().length();
            try {
                input.setSelection(safeSelectionIndex(display.length(), actualLen));
            } catch (Exception ignored) {
            }
        }
        syncingInput = false;
        syncSearchInputEllipsize();
        updateAfterImeInput(resetCandidates);
    }

    private void syncTvPinyinBarVisibility() {
        if (!a.isTvDevice()) return;
        boolean imeMode = imeActive || imeDraft.composing();
        boolean composing = !imeMode && keyboard != null && !keyboard.composition().isEmpty();
        if (tvReservedSuggestZone != null) {
            // Keep tvReservedSuggestZone, tvLeftSuggestionScroll, and tvPinyinSlot ALWAYS visible
            // at fixed heights so the keyboard below has strictly 0px vertical shift across all
            // empty / composing / suggestion states.
            tvReservedSuggestZone.setVisibility(View.VISIBLE);
            if (tvLeftSuggestionScroll != null) {
                tvLeftSuggestionScroll.setVisibility(View.VISIBLE);
            }
            if (tvPinyinSlot != null) {
                tvPinyinSlot.setVisibility(View.VISIBLE);
            }
            if (tvPinyinIdleHint != null) {
                tvPinyinIdleHint.setVisibility((imeMode || composing) ? View.GONE : View.VISIBLE);
            }
            if (composition != null) {
                if (imeMode) {
                    composition.setBackground(null);
                    composition.setPadding(a.dp(2), 0, a.dp(2), 0);
                    composition.setTextColor(TEXT_SECONDARY);
                    composition.setTypeface(null, Typeface.NORMAL);
                    composition.setMaxWidth(Integer.MAX_VALUE);
                    composition.setEllipsize(TextUtils.TruncateAt.END);
                    composition.setVisibility(View.VISIBLE);
                } else if (composing) {
                    if (tvCompositionBadgeBg != null) {
                        composition.setBackground(tvCompositionBadgeBg);
                    }
                    composition.setPadding(a.dp(7), a.dp(2), a.dp(7), a.dp(2));
                    composition.setTextColor(TEXT_PRIMARY);
                    composition.setTypeface(null, Typeface.BOLD);
                    composition.setMaxWidth(a.dp(74));
                    composition.setEllipsize(TextUtils.TruncateAt.START);
                    composition.setText(keyboard.composition());
                    composition.setVisibility(View.VISIBLE);
                } else {
                    composition.setVisibility(View.GONE);
                }
            }
            if (candidates != null) {
                candidates.setVisibility(composing ? View.VISIBLE : View.GONE);
            }
            return;
        }
        boolean showComp = imeMode || composing;
        boolean showCand = composing;
        if (composition != null) {
            if (!showCand && !imeActive && !imeDraft.composing()) {
                composition.setText(
                        a.privateMode && keyboard != null ? modeLabel(keyboard.mode()) : "候选联想");
            }
            composition.setVisibility(showCand ? View.GONE : View.VISIBLE);
        }
        if (candidates != null) {
            candidates.setVisibility(showCand ? View.VISIBLE : View.GONE);
        }
    }

    void updateAfterImeInput() {
        updateAfterImeInput(true);
    }

    void updateAfterImeInput(boolean resetCandidates) {
        if (!current() || keyboard == null || composition == null) return;
        if (imeDraft.composing()) {
            composition.setText("输入法文字未确认，双击继续输入");
            syncTvPinyinBarVisibility();
            suspendForIme();
            return;
        }
        resultBody.setVisibility(View.VISIBLE);
        userMovedRightPaneFocus = false;
        composition.setText(
                keyboard.composition().isEmpty()
                        ? (keyboard.mode() == PinyinKeyboardModel.Mode.PINYIN
                                ? "输入拼音选候选字 · 双击输入框调系统输入法"
                                : "直接输入字母、数字或符号 · 双击调系统输入法")
                        : "拼音  " + keyboard.composition());
        syncTvPinyinBarVisibility();
        if (resetCandidates) candidatePage = 0;
        renderCandidates();
        updateTitleSuggestions();
        scheduleSearch();
    }

    private int tvLeftSuggestionChipHeightPx() {
        int slotDp = tvLeftMetrics != null ? tvLeftMetrics.suggestSlotHDp : 36;
        return a.dp(Math.max(22, slotDp - 8));
    }

    private List<String> collectTvDefaultLeftSuggestions() {
        if (a.privateMode) return Collections.emptyList();
        Set<String> merged = new LinkedHashSet<>();
        List<String> recent = history();
        for (int i = 0; i < recent.size() && merged.size() < 4; i++) {
            String item = recent.get(i);
            if (item != null && !item.trim().isEmpty()) {
                merged.add(item.trim());
            }
        }
        List<String> hotCached = HotTitleCatalog.cachedTitles();
        if (hotCached != null) {
            for (int i = 0; i < hotCached.size() && merged.size() < 6; i++) {
                String t = hotCached.get(i);
                if (t != null && !t.trim().isEmpty()) {
                    merged.add(t.trim());
                }
            }
        }
        if (merged.size() < 6) {
            List<Cms.Video> curated = collectTvHotRecommendations();
            for (int i = 0; i < curated.size() && merged.size() < 6; i++) {
                Cms.Video v = curated.get(i);
                if (v != null && v.title != null && !v.title.trim().isEmpty()) {
                    merged.add(v.title.trim());
                }
            }
        }
        return new ArrayList<>(merged);
    }

    private void renderTvLeftSuggestionGuide(String text) {
        if (tvLeftSuggestions == null || tvLeftSuggestionScroll == null) return;
        boolean hadFocus = isFocusInside(tvLeftSuggestions, a.getCurrentFocus());
        tvLeftSuggestions.removeAllViews();
        TextView guide = a.text(text, 11f, TEXT_MUTED);
        guide.setTag("search-left-sug-guide");
        guide.setSingleLine(true);
        guide.setEllipsize(TextUtils.TruncateAt.END);
        guide.setIncludeFontPadding(false);
        guide.setGravity(Gravity.CENTER_VERTICAL);
        guide.setAlpha(0.72f);
        guide.setFocusable(false);
        guide.setFocusableInTouchMode(false);
        guide.setClickable(false);
        guide.setPadding(a.dp(10), 0, a.dp(10), 0);
        int chipH = tvLeftSuggestionChipHeightPx();
        GradientDrawable gBg = new GradientDrawable();
        gBg.setColor(0x10ffffff);
        gBg.setStroke(Math.max(1, a.dp(0.8f)), 0x16ffffff);
        gBg.setCornerRadius(chipH * 0.5f);
        guide.setBackground(gBg);
        tvLeftSuggestions.addView(guide, new LinearLayout.LayoutParams(-2, chipH));
        tvLeftSuggestionScroll.scrollTo(0, 0);
        tvLeftSuggestionScroll.setVisibility(View.VISIBLE);
        if (hadFocus && input != null && input.isShown()) {
            input.requestFocus();
        }
    }

    private void renderTvLeftSuggestionPills(
            List<String> titles, final int expectedTicket, final boolean requireTicketMatch) {
        if (tvLeftSuggestions == null || tvLeftSuggestionScroll == null) return;
        if (titles == null || titles.isEmpty()) {
            renderTvLeftSuggestionGuide(requireTicketMatch ? "继续输入可实时联想片名…" : "输入首字母实时联想片名…");
            return;
        }
        boolean hadFocus = isFocusInside(tvLeftSuggestions, a.getCurrentFocus());
        tvLeftSuggestions.removeAllViews();
        int leftCap = Math.min(requireTicketMatch ? 5 : 6, titles.size());
        int chipH = tvLeftSuggestionChipHeightPx();
        Button firstChip = null;
        for (int i = 0; i < leftCap; i++) {
            final String lTitle = titles.get(i);
            final boolean isLastLeftSug = (i == leftCap - 1);
            final String chipTag = "search-left-sug:" + i;
            final Button lChip = new Button(a);
            lChip.setText(lTitle);
            lChip.setTag(chipTag);
            lChip.setAllCaps(false);
            lChip.setIncludeFontPadding(false);
            lChip.setStateListAnimator(null);
            lChip.setOutlineProvider(null);
            UiCompat.setDefaultFocusHighlightEnabled(lChip, false);
            lChip.setTextSize(11.5f);
            lChip.setSingleLine(true);
            lChip.setMaxWidth(a.dp(146));
            lChip.setEllipsize(TextUtils.TruncateAt.END);
            lChip.setMinWidth(0);
            lChip.setMinimumWidth(0);
            lChip.setMinHeight(0);
            lChip.setMinimumHeight(0);
            lChip.setPadding(a.dp(10), 0, a.dp(10), 0);
            final GradientDrawable lBg = new GradientDrawable();
            lBg.setColor(0xff202836);
            lBg.setStroke(Math.max(1, a.dp(0.8f)), 0x16ffffff);
            lBg.setCornerRadius(chipH * 0.5f);
            lChip.setBackground(lBg);
            lChip.setTextColor(TEXT_PRIMARY);
            lChip.setFocusable(true);
            lChip.setFocusableInTouchMode(true);
            lChip.setOnClickListener(
                    v -> {
                        if (!current() || a.privateMode || imeDraft.composing()) return;
                        if (requireTicketMatch && renderedSuggestionTicket != suggestionSerial)
                            return;
                        imeDraft.clear();
                        keyboard.set(lTitle);
                        changed();
                        submit(true);
                    });
            final int chipStrokePx = Math.max(1, a.dp(0.8f));
            final FocusMotion.SpringHandle lChipSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            lChip,
                            1.04f,
                            p -> {
                                lBg.setColor(
                                        FocusMotion.lerpColor(0xff202836, TvV17Theme.FOCUS, p));
                                lBg.setStroke(
                                        chipStrokePx,
                                        FocusMotion.lerpColor(0x16ffffff, Color.TRANSPARENT, p));
                                lChip.setTextColor(
                                        FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                            });
            lChip.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) {
                            lastLeftFocusTag = chipTag;
                            tvLeftSuggestionScroll.post(
                                    () -> {
                                        if (tvLeftSuggestionScroll == null
                                                || lChip.getParent() == null) return;
                                        int sw = tvLeftSuggestionScroll.getWidth();
                                        if (sw > 0) {
                                            int tx =
                                                    Math.max(
                                                            0,
                                                            lChip.getLeft()
                                                                    - (sw - lChip.getWidth()) / 2);
                                            tvLeftSuggestionScroll.smoothScrollTo(tx, 0);
                                        }
                                    });
                        }
                        lChipSpring.setFocused(focused);
                    });
            if (isLastLeftSug) {
                lChip.setOnKeyListener(
                        (v, keyCode, event) -> {
                            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                    && event.getAction() == KeyEvent.ACTION_DOWN) {
                                return focusRightFromLeft();
                            }
                            return physicalKey(keyCode, event);
                        });
            } else {
                lChip.setOnKeyListener((v, keyCode, event) -> physicalKey(keyCode, event));
            }
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-2, chipH);
            lLp.rightMargin = a.dp(6);
            tvLeftSuggestions.addView(lChip, lLp);
            if (firstChip == null) firstChip = lChip;
        }
        tvLeftSuggestionScroll.scrollTo(0, 0);
        tvLeftSuggestionScroll.setVisibility(View.VISIBLE);
        if (hadFocus && firstChip != null) {
            firstChip.requestFocus();
        }
    }

    private void populateTvDefaultLeftSuggestions() {
        if (!a.isTvDevice() || tvReservedSuggestZone == null || tvLeftSuggestions == null) return;
        if (a.privateMode || imeDraft.composing()) {
            renderTvLeftSuggestionGuide(imeDraft.composing() ? "输入法组词中，确认后联想…" : "输入首字母实时联想片名…");
            return;
        }
        List<String> defaults = collectTvDefaultLeftSuggestions();
        if (defaults.isEmpty()) {
            renderTvLeftSuggestionGuide("输入首字母实时联想片名…");
        } else {
            renderTvLeftSuggestionPills(defaults, suggestionSerial, false);
        }
    }

    private void cancelOnlineSuggestionWork() {
        onlineSuggestSerial++;
        if (pendingOnlineSuggest != null) {
            a.ui.removeCallbacks(pendingOnlineSuggest);
            pendingOnlineSuggest = null;
        }
        if (onlineSuggestWork != null) {
            onlineSuggestWork.cancel(true);
            onlineSuggestWork = null;
        }
    }

    private void cancelPendingSuggestionWork() {
        suggestionSerial++;
        renderedSuggestionTicket = -1;
        suggestedQuery = null;
        suggestionUiCallbackPending = false;
        cancelOnlineSuggestionWork();
        if (suggestionWork != null) {
            suggestionWork.cancel(true);
            suggestionWork = null;
        }
    }

    void cancelSuggestions() {
        cancelPendingSuggestionWork();
        lastRenderedSuggestionValues = Collections.emptyList();
        lastRenderedSuggestionQuery = "";
        renderedSuggestionTicket = -1;
        if (titleSuggestions != null) titleSuggestions.removeAllViews();
        if (suggestionScroll != null) suggestionScroll.setVisibility(View.GONE);
        if (tvReservedSuggestZone != null && tvLeftSuggestionScroll != null) {
            tvLeftSuggestionScroll.setVisibility(View.VISIBLE);
        }
    }

    void onHotTitlesReady() {
        if (!current() || a.privateMode || keyboard == null || imeDraft.composing()) return;
        if (userMovedRightPaneFocus && !submitted.isEmpty()) return;
        // Keep the focused chip stable while the user is about to confirm it.
        if (focusedTag(tvLeftSuggestions) != null || focusedTag(titleSuggestions) != null) return;
        suggestedQuery = null;
        updateTitleSuggestions();
    }

    void updateTitleSuggestions() {
        updateTitleSuggestions(false);
    }

    private void updateTitleSuggestions(final boolean suppressAutoSearch) {
        if (suggestionScroll == null || !current() || keyboard == null) return;
        if (a.privateMode || imeDraft.composing()) {
            if (a.privateMode) TvOnlineSuggest.clearCache();
            hasTitleSuggestionsMatched = false;
            cancelSuggestions();
            if (a.isTvDevice() && tvReservedSuggestZone != null) {
                populateTvDefaultLeftSuggestions();
            }
            return;
        }
        final String rawQuery = keyboard.query();
        final String query = TvSearchMatcher.isBlankQuery(rawQuery) ? "" : rawQuery.trim();
        if (query.equals(suggestedQuery)) {
            if (query.isEmpty()
                    && a.isTvDevice()
                    && tvReservedSuggestZone != null
                    && tvLeftSuggestions != null
                    && tvLeftSuggestions.getChildCount() == 0) {
                populateTvDefaultLeftSuggestions();
            }
            return;
        }
        if (query.isEmpty()) {
            cancelSuggestions();
            hasTitleSuggestionsMatched = false;
            if (!suppressAutoSearch) {
                predictedTitle = "";
                predictedFor = "";
            }
            suggestedQuery = query;
            if (a.isTvDevice() && tvReservedSuggestZone != null) {
                populateTvDefaultLeftSuggestions();
            }
            return;
        }
        // Keep existing suggestion chips mounted while the next non-empty query resolves (<1ms)
        // to eliminate candidate strip flicker during rapid remote typing and backspacing.
        cancelPendingSuggestionWork();
        hasTitleSuggestionsMatched = false;
        if (!suppressAutoSearch) {
            predictedTitle = "";
            predictedFor = "";
        }
        suggestedQuery = query;
        final int ticket = suggestionSerial;
        final boolean composingPinyin = a.isTvDevice() && !keyboard.composition().isEmpty();
        final boolean numericInitialsAuto =
                a.isTvDevice()
                        && keyboard.composition().isEmpty()
                        && isNumericInitialsQuery(
                                query, keyboard.mode(), keyboard.hasPinyinOrigin());
        final boolean pendingNumericTransition =
                a.isTvDevice()
                        && keyboard.composition().isEmpty()
                        && isPendingNumericInitialsTransition(
                                query, keyboard.mode(), keyboard.hasPinyinOrigin());
        final boolean pinyinInput =
                composingPinyin || numericInitialsAuto || pendingNumericTransition;
        final List<String> recentTitles = history();
        suggestionUiCallbackPending = true;
        try {
            suggestionWork =
                    a.phoneticWork.submit(
                            () -> {
                                if (a.phonetic == null)
                                    try {
                                        a.phoneticReady.await(
                                                8, java.util.concurrent.TimeUnit.SECONDS);
                                    } catch (InterruptedException cancelled) {
                                        Thread.currentThread().interrupt();
                                        return;
                                    }
                                if (Thread.currentThread().isInterrupted()) return;
                                PhoneticSearchIndex index = a.phonetic;
                                final int sugCap = a.isTvDevice() ? 12 : 8;
                                final List<String> localValues =
                                        index == null
                                                ? Collections.emptyList()
                                                : index.suggestTitles(
                                                        query, sugCap, pinyinInput, recentTitles);
                                final TvOnlineSuggest.Result cachedOnline =
                                        a.privateMode
                                                ? TvOnlineSuggest.Result.EMPTY
                                                : TvOnlineSuggest.peekCachedDetailed(query, false);
                                final boolean usedCachedOnline = !cachedOnline.isEmpty();
                                final List<String> initialValues =
                                        usedCachedOnline
                                                ? TvOnlineSuggest.mergeDetailedSuggestions(
                                                        cachedOnline,
                                                        localValues,
                                                        query,
                                                        index,
                                                        sugCap)
                                                : localValues;
                                final String strongInitialPrediction =
                                        TvOnlineSuggest.selectAutoPrediction(
                                                initialValues,
                                                query,
                                                index,
                                                numericInitialsAuto,
                                                usedCachedOnline);
                                a.ui.post(
                                        () -> {
                                            if (ticket == suggestionSerial) {
                                                suggestionUiCallbackPending = false;
                                            }
                                            if (!acceptsTitleSuggestions(ticket, query)) return;
                                            applyTitleSuggestionResults(
                                                    ticket,
                                                    query,
                                                    initialValues,
                                                    strongInitialPrediction,
                                                    suppressAutoSearch,
                                                    usedCachedOnline);
                                            if (!usedCachedOnline
                                                    && !a.privateMode
                                                    && query.length() <= 36) {
                                                scheduleOnlineTitleSuggestions(
                                                        ticket,
                                                        query,
                                                        localValues,
                                                        index,
                                                        numericInitialsAuto,
                                                        suppressAutoSearch);
                                            }
                                        });
                            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            suggestionWork = null;
            suggestionUiCallbackPending = false;
        }
    }

    private void scheduleOnlineTitleSuggestions(
            final int ticket,
            final String query,
            final List<String> localValues,
            final PhoneticSearchIndex index,
            final boolean numericInitialsAuto,
            final boolean suppressAutoSearch) {
        if (a.privateMode || !acceptsTitleSuggestions(ticket, query)) return;
        cancelOnlineSuggestionWork();
        final int onlineTicket = onlineSuggestSerial;
        final Runnable dispatch =
                () -> {
                    pendingOnlineSuggest = null;
                    final boolean isPrivate = a.privateMode;
                    if (isPrivate
                            || !acceptsOnlineTitleSuggestions(ticket, onlineTicket, query)
                            || (userMovedRightPaneFocus && !submitted.isEmpty())
                            || tvLeftCollapsed) return;
                    try {
                        onlineSuggestWork =
                                TvOnlineSuggest.submit(
                                        () -> {
                                            if (isPrivate
                                                    || a.privateMode
                                                    || Thread.currentThread().isInterrupted()) {
                                                return;
                                            }
                                            final int sugCap = a.isTvDevice() ? 12 : 8;
                                            final TvOnlineSuggest.Result online =
                                                    TvOnlineSuggest.fetchDetailed(
                                                            query, isPrivate, index, sugCap);
                                            if (online.isEmpty()
                                                    || Thread.currentThread().isInterrupted()) {
                                                return;
                                            }
                                            final List<String> merged =
                                                    TvOnlineSuggest.mergeDetailedSuggestions(
                                                            online,
                                                            localValues,
                                                            query,
                                                            index,
                                                            sugCap);
                                            final String strongMerged =
                                                    TvOnlineSuggest.selectAutoPrediction(
                                                            merged,
                                                            query,
                                                            index,
                                                            numericInitialsAuto,
                                                            true);
                                            a.ui.post(
                                                    () -> {
                                                        if (a.privateMode
                                                                || !acceptsOnlineTitleSuggestions(
                                                                        ticket, onlineTicket, query)
                                                                || (userMovedRightPaneFocus
                                                                        && !submitted.isEmpty())
                                                                || tvLeftCollapsed) return;
                                                        // Keep suggestion pills/cards stable if
                                                        // the viewer already moved D-pad focus onto
                                                        // a suggestion to confirm it.
                                                        if (focusedTag(tvLeftSuggestions) != null
                                                                || focusedTag(titleSuggestions)
                                                                        != null
                                                                || (showingTvLiveSuggestions
                                                                        && focusedTag(
                                                                                        tvRecentContainer)
                                                                                != null)) {
                                                            return;
                                                        }
                                                        applyTitleSuggestionResults(
                                                                ticket,
                                                                query,
                                                                merged,
                                                                strongMerged,
                                                                suppressAutoSearch,
                                                                true);
                                                    });
                                        });
                    } catch (java.util.concurrent.RejectedExecutionException ignored) {
                        onlineSuggestWork = null;
                    }
                };
        pendingOnlineSuggest = dispatch;
        a.ui.postDelayed(dispatch, 130L);
    }

    private void applyTitleSuggestionResults(
            final int ticket,
            final String query,
            final List<String> values,
            final String strongPrediction,
            final boolean suppressAutoSearch,
            final boolean fromOnline) {
        if (a.isTvDevice() && !suppressAutoSearch) {
            boolean composingPinyin = !keyboard.composition().isEmpty();
            boolean numericInitialsAuto =
                    keyboard.composition().isEmpty()
                            && isNumericInitialsQuery(
                                    query, keyboard.mode(), keyboard.hasPinyinOrigin());
            boolean pendingNumericTransition =
                    keyboard.composition().isEmpty()
                            && isPendingNumericInitialsTransition(
                                    query, keyboard.mode(), keyboard.hasPinyinOrigin());
            boolean shouldPredict =
                    composingPinyin || numericInitialsAuto || pendingNumericTransition;
            if (shouldPredict) {
                boolean changedPrediction =
                        !query.equals(predictedFor) || !strongPrediction.equals(predictedTitle);
                predictedFor = query;
                predictedTitle = strongPrediction;
                if (!shouldSuppressTvTypingAutoSearch(
                                true,
                                composingPinyin,
                                numericInitialsAuto,
                                pendingNumericTransition)
                        && (!fromOnline || changedPrediction)) {
                    scheduleSearch();
                }
            }
        }
        hasTitleSuggestionsMatched = !values.isEmpty();
        if (keyboard != null
                && !keyboard.composition().isEmpty()
                && keyboard.candidates().isEmpty()) {
            renderCandidates();
        }
        renderedSuggestionTicket = ticket;
        boolean showRightLivePanel =
                a.isTvDevice()
                        && tvRecentContainer != null
                        && submitted.isEmpty()
                        && !TvSearchMatcher.isBlankQuery(query);
        if (values.equals(lastRenderedSuggestionValues)
                && query.equals(lastRenderedSuggestionQuery)
                && !values.isEmpty()
                && ((showRightLivePanel && showingTvLiveSuggestions)
                        || (!showRightLivePanel && titleSuggestions.getChildCount() > 0))) {
            return;
        }
        lastRenderedSuggestionQuery = query;
        lastRenderedSuggestionValues =
                values.isEmpty() ? Collections.emptyList() : new ArrayList<>(values);
        titleSuggestions.removeAllViews();
        if (showRightLivePanel) {
            showTvLiveSuggestions(query, values);
        }
        if (values.isEmpty()) {
            suggestionScroll.setVisibility(View.GONE);
            if (a.isTvDevice() && tvReservedSuggestZone != null) {
                renderTvLeftSuggestionGuide("继续输入可实时联想片名…");
            }
            return;
        }
        if (a.isTvDevice() && tvLeftSuggestions != null && tvLeftSuggestionScroll != null) {
            renderTvLeftSuggestionPills(values, ticket, true);
        }
        if (showRightLivePanel) {
            // Right pane already displays the full 2-column TVBox/OK影视 live suggestion list.
            suggestionScroll.setVisibility(View.GONE);
            return;
        }
        TextView label = a.text("片名补全", 11.5f, TEXT_MUTED);
        label.setTypeface(null, Typeface.BOLD);
        label.setPadding(0, 0, a.dp(8), 0);
        titleSuggestions.addView(label);
        for (int sugIdx = 0; sugIdx < values.size(); sugIdx++) {
            final String title = values.get(sugIdx);
            final boolean isFirstSuggestion = (sugIdx == 0);
            final Button choice = new Button(a);
            choice.setText(title);
            choice.setTag("search-title:" + title);
            choice.setAllCaps(false);
            choice.setIncludeFontPadding(false);
            choice.setStateListAnimator(null);
            choice.setOutlineProvider(null);
            UiCompat.setDefaultFocusHighlightEnabled(choice, false);
            choice.setTextSize(12.5f);
            choice.setSingleLine(true);
            choice.setMaxWidth(a.dp(210));
            choice.setEllipsize(TextUtils.TruncateAt.END);
            choice.setMinWidth(0);
            choice.setMinimumWidth(0);
            choice.setMinHeight(0);
            choice.setMinimumHeight(0);
            choice.setPadding(a.dp(14), 0, a.dp(14), 0);
            final GradientDrawable cBg = new GradientDrawable();
            cBg.setColor(BG_FILTER);
            cBg.setCornerRadius(a.dp(16));
            choice.setBackground(cBg);
            choice.setTextColor(TEXT_PRIMARY);
            choice.setFocusable(true);
            choice.setFocusableInTouchMode(true);
            choice.setOnClickListener(
                    v -> {
                        if (!current()
                                || renderedSuggestionTicket != suggestionSerial
                                || a.privateMode
                                || imeDraft.composing()) return;
                        imeDraft.clear();
                        keyboard.set(title);
                        changed();
                        submit(true);
                    });
            final FocusMotion.SpringHandle cSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            choice,
                            1.04f,
                            p -> {
                                cBg.setColor(FocusMotion.lerpColor(BG_FILTER, TvV17Theme.FOCUS, p));
                                choice.setTextColor(
                                        FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                            });
            choice.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused && suggestionScroll != null) {
                            userMovedRightPaneFocus = true;
                            suggestionScroll.post(
                                    () -> {
                                        if (suggestionScroll == null || choice.getParent() == null)
                                            return;
                                        int sw = suggestionScroll.getWidth();
                                        if (sw > 0) {
                                            int tx =
                                                    Math.max(
                                                            0,
                                                            choice.getLeft()
                                                                    - (sw - choice.getWidth()) / 2);
                                            suggestionScroll.smoothScrollTo(tx, 0);
                                        }
                                    });
                        }
                        cSpring.setFocused(focused);
                    });
            if (a.isTvDevice()) {
                choice.setOnKeyListener(
                        (v, keyCode, event) -> {
                            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                            if (isFirstSuggestion && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                                return restoreLeftFocus();
                            }
                            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                                if (focusSelectedResultsInternal()) return true;
                                if (tvRecentContainer != null
                                        && tvRecentContainer.getVisibility() == View.VISIBLE) {
                                    View dCard = findFirstDiscoverCard(tvRecentContainer);
                                    if (dCard == null)
                                        dCard = findFirstFocusable(tvRecentContainer);
                                    if (dCard != null) {
                                        dCard.requestFocus();
                                        return true;
                                    }
                                }
                                return focusActiveFilterPill();
                            }
                            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                                if (focusActiveFilterPill()) return true;
                                if (groupScopeBtn != null && groupScopeBtn.isShown()) {
                                    groupScopeBtn.requestFocus();
                                    return true;
                                }
                            }
                            return false;
                        });
            }
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, a.dp(28));
            size.rightMargin = a.dp(8);
            titleSuggestions.addView(choice, size);
        }
        suggestionScroll.scrollTo(0, 0);
        suggestionScroll.setVisibility(View.VISIBLE);
    }

    boolean acceptsTitleSuggestions(int ticket, String query) {
        return current()
                && ticket == suggestionSerial
                && !a.privateMode
                && !imeDraft.composing()
                && keyboard != null
                && query.equals(keyboard.query().trim());
    }

    boolean acceptsOnlineTitleSuggestions(int ticket, int onlineTicket, String query) {
        return onlineTicket == onlineSuggestSerial && acceptsTitleSuggestions(ticket, query);
    }

    private Button addTvCandidateButton(
            LinearLayout row,
            String label,
            final String tag,
            final Runnable action,
            int fixedW,
            float weight,
            boolean enabled,
            final boolean rightEdgeToContent) {
        final Button b = new Button(a);
        b.setText(label);
        b.setTag(tag);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(12f);
        b.setTextColor(TEXT_PRIMARY);
        b.setPadding(a.dp(2), 0, a.dp(2), 0);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            b.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
            b.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        }
        int slotDp = tvLeftMetrics != null ? tvLeftMetrics.pinyinSlotHDp : 32;
        int btnH = a.dp(Math.max(20, slotDp - 6));
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(BG_KEY);
        bg.setCornerRadius(a.dp(7));
        b.setBackground(bg);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setEnabled(enabled);
        b.setFocusable(enabled);
        b.setFocusableInTouchMode(enabled);
        b.setClickable(enabled);
        b.setAlpha(enabled ? 1f : 0.32f);
        b.setOnClickListener(
                v -> {
                    if (!current() || !b.isEnabled()) return;
                    if (imeDraft.composing()) {
                        a.toast("输入法文字尚未确认，请双击输入框继续或取消");
                        return;
                    }
                    action.run();
                });
        final FocusMotion.SpringHandle candSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        b,
                        1.04f,
                        p -> {
                            bg.setColor(FocusMotion.lerpColor(BG_KEY, TvV17Theme.FOCUS, p));
                            b.setTextColor(FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                        });
        b.setOnFocusChangeListener(
                (v, focus) -> {
                    if (focus) lastLeftFocusTag = tag;
                    candSpring.setFocused(focus);
                });
        b.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (rightEdgeToContent
                            && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        return focusRightFromLeft();
                    }
                    return physicalKey(keyCode, event);
                });
        LinearLayout.LayoutParams lp =
                fixedW > 0
                        ? new LinearLayout.LayoutParams(fixedW, btnH)
                        : new LinearLayout.LayoutParams(0, btnH, weight);
        lp.setMargins(a.dp(2), 0, a.dp(2), 0);
        row.addView(b, lp);
        return b;
    }

    void renderCandidates() {
        if (candidates == null || keyboard == null) return;
        String prevFocusedTag = focusedTag(candidates);
        candidates.removeAllViews();
        syncTvPinyinBarVisibility();
        List<PinyinKeyboardModel.Candidate> values = keyboard.candidates();
        if (values.isEmpty()) {
            TextView hint =
                    a.text(
                            formatEmptyCandidateHint(
                                    keyboard.composition(), hasTitleSuggestionsMatched),
                            11,
                            TEXT_MUTED);
            hint.setSingleLine(true);
            hint.setEllipsize(TextUtils.TruncateAt.END);
            hint.setIncludeFontPadding(false);
            hint.setFocusable(false);
            candidates.addView(hint);
            return;
        }
        if (a.isTvDevice() && tvReservedSuggestZone != null) {
            int perPage = tvFontScale > 1.15f ? 4 : 5;
            int pages = (values.size() + perPage - 1) / perPage;
            candidatePage = Math.max(0, Math.min(candidatePage, pages - 1));
            final int page = candidatePage;
            int startIdx = page * perPage;
            int endIdx = Math.min(values.size(), startIdx + perPage);
            boolean prevEnabled = page > 0;
            boolean nextEnabled = page < pages - 1;
            int navW = a.dp(20);
            Button prevBtn =
                    addTvCandidateButton(
                            candidates,
                            "‹",
                            "candidate-previous",
                            () -> {
                                candidatePage = Math.max(0, candidatePage - 1);
                                renderCandidates();
                            },
                            navW,
                            0f,
                            prevEnabled,
                            false);
            Button firstCand = null;
            for (int i = startIdx; i < endIdx; i++) {
                final PinyinKeyboardModel.Candidate candidate = values.get(i);
                boolean isLastVisibleAndNoNext = (i == endIdx - 1) && !nextEnabled;
                Button cb =
                        addTvCandidateButton(
                                candidates,
                                candidate.text,
                                "candidate:" + candidate.text,
                                () -> {
                                    keyboard.select(candidate);
                                    changed();
                                    View first = a.root.findViewWithTag("search-key:a");
                                    if (first != null) first.requestFocus();
                                },
                                0,
                                1f,
                                true,
                                isLastVisibleAndNoNext);
                if (firstCand == null) firstCand = cb;
            }
            Button nextBtn =
                    addTvCandidateButton(
                            candidates,
                            "›",
                            "candidate-next",
                            () -> {
                                candidatePage = Math.min(pages - 1, candidatePage + 1);
                                renderCandidates();
                            },
                            navW,
                            0f,
                            nextEnabled,
                            true);
            if ("candidate-previous".equals(prevFocusedTag)) {
                if (prevBtn.isFocusable()) prevBtn.requestFocus();
                else if (firstCand != null) firstCand.requestFocus();
            } else if ("candidate-next".equals(prevFocusedTag)) {
                if (nextBtn.isFocusable()) nextBtn.requestFocus();
                else if (firstCand != null) firstCand.requestFocus();
            }
            return;
        }
        int pages = (values.size() + 5) / 6;
        candidatePage = Math.max(0, Math.min(candidatePage, pages - 1));
        final int page = candidatePage;
        keyButton(
                        candidates,
                        "‹",
                        "candidate-previous",
                        () -> {
                            candidatePage = Math.max(0, candidatePage - 1);
                            renderCandidates();
                        },
                        1)
                .setEnabled(page > 0);
        for (int i = page * 6; i < Math.min(values.size(), page * 6 + 6); i++) {
            final PinyinKeyboardModel.Candidate candidate = values.get(i);
            keyButton(
                    candidates,
                    candidate.text,
                    "candidate:" + candidate.text,
                    () -> {
                        keyboard.select(candidate);
                        changed();
                        if (a.isTvDevice()) submit(false);
                        View first = a.root.findViewWithTag("search-key:a");
                        if (first != null) first.requestFocus();
                    },
                    1);
        }
        keyButton(
                        candidates,
                        "›",
                        "candidate-next",
                        () -> {
                            candidatePage = Math.min(pages - 1, candidatePage + 1);
                            renderCandidates();
                        },
                        1)
                .setEnabled(page < pages - 1);
    }

    private String predictedTitle = "", predictedFor = "";
    private boolean suggestionUiCallbackPending;
    private long lastTypingInputMs;

    /**
     * Matches TV pinyin-origin numeric-initials queries like {@code "zl2"}, {@code "qyn2"},
     * {@code "lldq2"}, or {@code "sdyjq10"} (2–12 ASCII letters followed by 1–2 sequel digits)
     * while preserving literal English/numeric searches ({@code "NBA"}, {@code "F1"}, {@code "A24"},
     * {@code "007"}, {@code "2012"}, {@code "Mode.LETTERS"}, remote/IME input).
     */
    static boolean isNumericInitialsQuery(
            String query, PinyinKeyboardModel.Mode mode, boolean startedFromPinyin) {
        if (!startedFromPinyin || mode == PinyinKeyboardModel.Mode.LETTERS || query == null) {
            return false;
        }
        String q = query.trim();
        int len = q.length();
        if (len < 3 || len > 14) return false;
        int letters = 0;
        while (letters < len) {
            char c = q.charAt(letters);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) letters++;
            else break;
        }
        int digits = len - letters;
        if (letters < 2 || letters > 12 || digits < 1 || digits > 2) return false;
        for (int i = letters; i < len; i++) {
            char c = q.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /**
     * Detects the brief transition where a TV user typed pinyin initials (e.g. {@code "zl"}) and
     * tapped {@code 123} ({@link PinyinKeyboardModel.Mode#NUMBERS}) on the way to press a sequel
     * digit so switching to {@code 123} does not fire a throwaway literal {@code "zl"} search.
     */
    static boolean isPendingNumericInitialsTransition(
            String query, PinyinKeyboardModel.Mode mode, boolean startedFromPinyin) {
        if (!startedFromPinyin || mode != PinyinKeyboardModel.Mode.NUMBERS || query == null) {
            return false;
        }
        String q = query.trim();
        int len = q.length();
        if (len < 2 || len > 12) return false;
        for (int i = 0; i < len; i++) {
            char c = q.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) return false;
        }
        return true;
    }

    /**
     * Prevents premature raw-syllable or literal-alphanumeric auto-search firing during the ~5ms
     * window while {@code suggestionWork} is still computing {@code predictedTitle}.
     */
    static boolean shouldWaitForSuggestionBeforeAutoSearch(
            boolean isTv,
            String typed,
            boolean composingPinyin,
            boolean numericInitialsAuto,
            boolean pendingNumericTransition,
            String predictedFor,
            boolean suggestionCallbackPending) {
        if (!isTv || !suggestionCallbackPending || typed == null || typed.isEmpty()) return false;
        if (!(composingPinyin || numericInitialsAuto || pendingNumericTransition)) return false;
        return !typed.equals(predictedFor);
    }

    /**
     * Adaptive TV auto-search debounce that cuts continuous-typing multi-source request bursts
     * while keeping finalized queries and numeric-initials sequels responsive.
     */
    static long computeTvAutoSearchDelayMs(
            boolean isTv,
            String typed,
            boolean composingPinyin,
            boolean numericInitialsAuto,
            boolean pendingNumericTransition,
            boolean rapidTyping) {
        if (!isTv) return 650L;
        if (pendingNumericTransition) return 1200L;
        if (numericInitialsAuto) return 520L;
        int len = typed == null ? 0 : typed.trim().length();
        if (composingPinyin) {
            if (len <= 2) return rapidTyping ? 1050L : 900L;
            if (len == 3) return rapidTyping ? 850L : 720L;
            return rapidTyping ? 700L : 580L;
        }
        boolean asciiShort = len > 0 && len <= 2 && isPureAsciiToken(typed);
        if (asciiShort) return 700L;
        return 480L;
    }

    private static boolean isPureAsciiToken(String text) {
        if (text == null || text.isEmpty()) return false;
        String s = text.trim();
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 128) return false;
        }
        return true;
    }

    static boolean isAsciiInitialsToken(String text) {
        if (text == null) return false;
        String s = text.trim();
        int len = s.length();
        if (len < 2 || len > 16) return false;
        boolean hasLetter = false;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                hasLetter = true;
            } else if (c >= '0' && c <= '9') {
                if (!hasLetter) return false;
            } else {
                return false;
            }
        }
        return hasLetter;
    }

    static boolean hasFullSyllableCandidate(
            String composition, List<PinyinKeyboardModel.Candidate> choices) {
        if (composition == null || composition.isEmpty() || choices == null || choices.isEmpty()) {
            return false;
        }
        PinyinKeyboardModel.Candidate first = choices.get(0);
        return first != null && composition.equals(first.syllable);
    }

    /**
     * TVBox / 影视仓 / OK影视-aligned auto-search gate: while typing pinyin initials or numeric
     * sequel initials on the TV keyboard, update live suggestions immediately instead of firing
     * premature multi-source spider storms.
     */
    static boolean shouldSuppressTvTypingAutoSearch(
            boolean isTv,
            boolean composingPinyin,
            boolean numericInitialsAuto,
            boolean pendingNumericTransition) {
        return isTv && (composingPinyin || numericInitialsAuto || pendingNumericTransition);
    }

    static boolean shouldResolveOnlineBeforeExplicitSubmit(
            boolean isTv,
            boolean remember,
            boolean privateMode,
            String composition,
            String committed,
            boolean hasSingleCharCandidates,
            boolean hasPrediction,
            boolean hasOnlineCache) {
        if (!isTv
                || !remember
                || privateMode
                || hasSingleCharCandidates
                || hasPrediction
                || hasOnlineCache) {
            return false;
        }
        if (composition == null || composition.trim().isEmpty()) return false;
        if (committed != null && !committed.trim().isEmpty()) return false;
        return isAsciiInitialsToken(composition);
    }

    private String effectiveSearchTerm() {
        return effectiveSearchTerm(false);
    }

    private String effectiveSearchTerm(boolean allowSyncLookup) {
        if (keyboard == null) return "";
        String typed = keyboard.query().trim();
        if (!a.isTvDevice()) return typed;
        if (keyboard.composition().isEmpty()) {
            if (isNumericInitialsQuery(typed, keyboard.mode(), keyboard.hasPinyinOrigin())) {
                if (!predictedTitle.isEmpty() && typed.equals(predictedFor)) {
                    return predictedTitle;
                }
                if (allowSyncLookup && a.phonetic != null && !typed.equals(predictedFor)) {
                    List<String> syncVals = a.phonetic.suggestTitles(typed, 8, true, history());
                    TvOnlineSuggest.Result cached =
                            a.privateMode
                                    ? TvOnlineSuggest.Result.EMPTY
                                    : TvOnlineSuggest.peekCachedDetailed(typed, false);
                    List<String> merged =
                            cached.isEmpty()
                                    ? syncVals
                                    : TvOnlineSuggest.mergeDetailedSuggestions(
                                            cached, syncVals, typed, a.phonetic, 8);
                    String picked =
                            TvOnlineSuggest.selectAutoPrediction(
                                    merged, typed, a.phonetic, true, !cached.isEmpty());
                    if (!picked.isEmpty()) {
                        predictedFor = typed;
                        predictedTitle = picked;
                        return picked;
                    }
                }
                return typed;
            }
            if (isPendingNumericInitialsTransition(
                    typed, keyboard.mode(), keyboard.hasPinyinOrigin())) {
                if (!predictedTitle.isEmpty() && typed.equals(predictedFor)) {
                    return predictedTitle;
                }
            }
            return typed;
        }
        if (!predictedTitle.isEmpty() && typed.equals(predictedFor)) return predictedTitle;
        if (allowSyncLookup
                && a.phonetic != null
                && !typed.isEmpty()
                && !typed.equals(predictedFor)) {
            List<String> syncVals = a.phonetic.suggestTitles(typed, 8, true, history());
            TvOnlineSuggest.Result cached =
                    a.privateMode
                            ? TvOnlineSuggest.Result.EMPTY
                            : TvOnlineSuggest.peekCachedDetailed(typed, false);
            List<String> merged =
                    cached.isEmpty()
                            ? syncVals
                            : TvOnlineSuggest.mergeDetailedSuggestions(
                                    cached, syncVals, typed, a.phonetic, 8);
            String picked =
                    TvOnlineSuggest.selectAutoPrediction(
                            merged, typed, a.phonetic, false, !cached.isEmpty());
            if (!picked.isEmpty()) {
                predictedFor = typed;
                predictedTitle = picked;
                return picked;
            }
        }
        List<PinyinKeyboardModel.Candidate> choices = keyboard.candidates();
        if (hasFullSyllableCandidate(keyboard.composition(), choices)) {
            return keyboard.committed() + choices.get(0).text;
        }
        String committed = keyboard.committed().trim();
        if (!committed.isEmpty()) return committed;
        return allowSyncLookup ? typed : "";
    }

    void scheduleSearch() {
        if (!current() || keyboard == null || imeDraft.composing()) return;
        // One initial or active TVBox-style initials typing keeps completion live in the right
        // suggestion panel without firing premature multi-source spider storms.
        String typed = keyboard.query().trim();
        boolean initialsOnly =
                a.isTvDevice()
                        && typed.length() == 1
                        && ((typed.charAt(0) >= 'a' && typed.charAt(0) <= 'z')
                                || (typed.charAt(0) >= 'A' && typed.charAt(0) <= 'Z'));
        boolean composingPinyin = a.isTvDevice() && !keyboard.composition().isEmpty();
        boolean numericInitialsAuto =
                a.isTvDevice()
                        && keyboard.composition().isEmpty()
                        && isNumericInitialsQuery(
                                typed, keyboard.mode(), keyboard.hasPinyinOrigin());
        boolean pendingNumericTransition =
                a.isTvDevice()
                        && keyboard.composition().isEmpty()
                        && isPendingNumericInitialsTransition(
                                typed, keyboard.mode(), keyboard.hasPinyinOrigin());
        boolean suppressTypingAuto =
                initialsOnly
                        || shouldSuppressTvTypingAutoSearch(
                                a.isTvDevice(),
                                composingPinyin,
                                numericInitialsAuto,
                                pendingNumericTransition)
                        || (a.isTvDevice() && typed.length() == 1 && submitted.isEmpty());
        if (!suppressTypingAuto
                && shouldWaitForSuggestionBeforeAutoSearch(
                        a.isTvDevice(),
                        typed,
                        composingPinyin,
                        numericInitialsAuto,
                        pendingNumericTransition,
                        predictedFor,
                        suggestionUiCallbackPending)) {
            if (pendingSearch != null) {
                a.ui.removeCallbacks(pendingSearch);
                pendingSearch = null;
            }
            return;
        }
        final String rawQuery = suppressTypingAuto ? "" : effectiveSearchTerm(false);
        String query = TvSearchMatcher.isBlankQuery(rawQuery) ? "" : rawQuery.trim();
        if (query.equals(edited)
                && (!query.isEmpty() || typed.isEmpty())
                && (pendingSearch != null || query.equals(submitted))) return;
        edited = query;
        if (pendingSearch != null) a.ui.removeCallbacks(pendingSearch);
        pendingSearch = null;
        ++searchSerial;
        restoringResults = false;
        pendingPaginationFocus = false;
        cancelWork();
        if (!query.equals(submitted)) {
            cache = null;
            results.clear();
            searchSites.clear();
            sourceScroll.clear();
            sourceFocus.clear();
            sourceLimits.clear();
            sourceScrollPos.clear();
            sourceScrollOffset.clear();
            clearCards();
            displayed.clear();
            displayedItems.clear();
            filterButtons.clear();
            filterBgs.clear();
            filterSprings.clear();
            filterNames.clear();
            renderedFilterLabels.clear();
            renderedFilterStates.clear();
            globalBudgetCapped = false;
            cacheDirty = false;
            if (sourceFilters != null) sourceFilters.removeAllViews();
            sourcePicker = null;
            pinnedSource = "";
            syncFilterBarVisibility(false);
            if (tvResultAdapter != null) tvResultAdapter.clearAll();
            if (!a.isTvDevice() && resultBody != null) resultBody.removeAllViews();
            resultGrid = null;
        }
        if (query.isEmpty()) {
            submitted = "";
            results.clear();
            clearCards();
            displayed.clear();
            displayedItems.clear();
            filterButtons.clear();
            filterBgs.clear();
            filterSprings.clear();
            filterNames.clear();
            renderedFilterLabels.clear();
            renderedFilterStates.clear();
            globalBudgetCapped = false;
            cacheDirty = false;
            if (sourceFilters != null) sourceFilters.removeAllViews();
            sourcePicker = null;
            pinnedSource = "";
            syncFilterBarVisibility(false);
            if (tvResultAdapter != null) tvResultAdapter.clearAll();
            if (!a.isTvDevice() && resultBody != null) resultBody.removeAllViews();
            resultGrid = null;
            updateResultHeader();
            if (a.isTvDevice() && !typed.isEmpty()) {
                if (status != null) {
                    status.setText("实时联想中 · 按 → 选择片名，或按「搜索」查找");
                }
                boolean freshSuggestions =
                        renderedSuggestionTicket == suggestionSerial
                                && typed.equals(lastRenderedSuggestionQuery);
                showTvLiveSuggestions(
                        typed,
                        freshSuggestions
                                ? lastRenderedSuggestionValues
                                : Collections.<String>emptyList());
            } else {
                if (status != null) {
                    status.setText(
                            activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                                    ? "输入关键词，搜索自配 PanSou、自定义接口与订阅盘搜源"
                                    : "输入关键词，搜索已启用的订阅影视源");
                }
                showHistory();
            }
            if (tvLeftCollapsed) expandLeftPanel(true);
            return;
        }
        updateResultHeader();
        if (status != null) status.setText("正在联想搜索 · " + query);
        if (tvHeaderTitle != null) tvHeaderTitle.setText("正在搜索「" + query + "」");
        boolean rapidTyping =
                lastTypingInputMs > 0L
                        && (android.os.SystemClock.uptimeMillis() - lastTypingInputMs) < 1200L;
        long delayMs =
                computeTvAutoSearchDelayMs(
                        a.isTvDevice(),
                        typed,
                        composingPinyin,
                        numericInitialsAuto,
                        pendingNumericTransition,
                        rapidTyping);
        pendingSearch =
                () -> {
                    pendingSearch = null;
                    if (current() && keyboard != null) {
                        String cur = effectiveSearchTerm(false);
                        String trimmedCur = TvSearchMatcher.isBlankQuery(cur) ? "" : cur.trim();
                        if (query.equals(trimmedCur)) submit(false);
                    }
                };
        a.ui.postDelayed(pendingSearch, delayMs);
    }

    void submit() {
        submit(true);
    }

    static final String SEARCH_SCOPE_ALL_DEPOTS = "__ALL_DEPOTS__";
    private static final long DEPOT_SEARCH_CACHE_TTL_MS = 15L * 60L * 1000L;
    private static final int MAX_DEPOTS_IN_SEARCH = 8;
    private static final Object DEPOT_CACHE_LOCK = new Object();
    private static String cachedDepotScopeKey = "";
    private static List<Cms.Site> cachedDepotExtraSites = Collections.emptyList();
    private static long cachedDepotLoadedAtMs = 0L;

    static void clearDepotSearchCache() {
        synchronized (DEPOT_CACHE_LOCK) {
            cachedDepotScopeKey = "";
            cachedDepotExtraSites = Collections.emptyList();
            cachedDepotLoadedAtMs = 0L;
        }
    }

    static boolean hasMultipleDepots(Cms.Config config) {
        return depotCount(config) > 1;
    }

    static int depotCount(Cms.Config config) {
        if (config == null || config.depots == null) return 0;
        int valid = 0;
        for (int i = 0; i < config.depots.length(); i++) {
            org.json.JSONObject row = config.depots.optJSONObject(i);
            if (row != null && !Cms.optSafeString(row, "url", "").trim().isEmpty()) {
                valid++;
            }
        }
        return valid;
    }

    private static String siteRouteFingerprint(Cms.Site site) {
        if (site == null) return "";
        String api = site.api == null ? "" : site.api.trim();
        String jar = site.jar == null ? "" : site.jar.trim();
        String ext = site.extSignature();
        return api + "\u0000" + jar + "\u0000" + ext;
    }

    static List<Cms.Site> mergeDepotSites(List<Cms.Site> baseSites, List<Cms.Site> extraSites) {
        List<Cms.Site> merged = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        Set<String> seenRoutes = new HashSet<>();
        if (baseSites != null) {
            for (Cms.Site s : baseSites) {
                if (s == null || s.key == null || s.key.isEmpty()) continue;
                seenKeys.add(s.key);
                seenRoutes.add(siteRouteFingerprint(s));
                merged.add(s);
            }
        }
        if (extraSites != null) {
            for (Cms.Site s : extraSites) {
                if (s == null || !s.searchable || s.key == null || s.key.isEmpty()) continue;
                if (!seenRoutes.add(siteRouteFingerprint(s))) continue;
                if (!seenKeys.add(s.key)) continue;
                merged.add(s);
            }
        }
        return merged;
    }

    interface DepotSitesCallback {
        void onReady(List<Cms.Site> sites);
    }

    static void loadAllDepotSearchSitesAsync(
            final MainActivity activity,
            final List<Cms.Site> baseSites,
            final DepotSitesCallback onReady) {
        if (activity == null || activity.config == null || !hasMultipleDepots(activity.config)) {
            onReady.onReady(
                    baseSites == null ? Collections.emptyList() : new ArrayList<>(baseSites));
            return;
        }
        final Cms.Config cfgSnap = activity.config;
        final String scopeKey =
                activity.privateMode
                        + "|"
                        + (cfgSnap.warehouse == null ? "" : cfgSnap.warehouse)
                        + "|"
                        + cfgSnap.depots.toString();
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (DEPOT_CACHE_LOCK) {
            if (scopeKey.equals(cachedDepotScopeKey)
                    && now - cachedDepotLoadedAtMs < DEPOT_SEARCH_CACHE_TTL_MS) {
                onReady.onReady(mergeDepotSites(baseSites, cachedDepotExtraSites));
                return;
            }
        }
        final List<Cms.Site> baseCopy =
                baseSites == null ? Collections.emptyList() : new ArrayList<>(baseSites);
        final String activeOrigin = cfgSnap.origin == null ? "" : cfgSnap.origin.trim();
        final List<String[]> depotSpecs = new ArrayList<>();
        for (int i = 0;
                i < cfgSnap.depots.length() && depotSpecs.size() < MAX_DEPOTS_IN_SEARCH;
                i++) {
            org.json.JSONObject row = cfgSnap.depots.optJSONObject(i);
            if (row == null) continue;
            String url = Cms.optSafeString(row, "url", "").trim();
            if (url.isEmpty() || url.equals(activeOrigin)) continue;
            String name = Cms.optSafeString(row, "name", "").trim();
            if (name.isEmpty()) name = "子仓 " + (i + 1);
            depotSpecs.add(new String[] {String.valueOf(i + 1), name, url});
        }
        if (depotSpecs.isEmpty()) {
            onReady.onReady(baseCopy);
            return;
        }
        activity.worker.execute(
                () -> {
                    List<Cms.Site> extra = new ArrayList<>();
                    java.util.concurrent.ExecutorService pool =
                            java.util.concurrent.Executors.newFixedThreadPool(
                                    Math.min(4, depotSpecs.size()),
                                    r -> {
                                        Thread t = new Thread(r, "tv-depot-search");
                                        t.setDaemon(true);
                                        return t;
                                    });
                    try {
                        List<java.util.concurrent.Future<List<Cms.Site>>> futures =
                                new ArrayList<>(depotSpecs.size());
                        for (final String[] spec : depotSpecs) {
                            futures.add(
                                    pool.submit(
                                            () -> {
                                                List<Cms.Site> found = new ArrayList<>();
                                                String depotIndex = spec[0];
                                                String depotName = spec[1];
                                                String depotUrl = spec[2];
                                                try {
                                                    String origin =
                                                            SourceController.importOrigin(depotUrl);
                                                    String raw =
                                                            SourceController.fetchImport(
                                                                    activity, depotUrl);
                                                    Cms.Config depotCfg =
                                                            Cms.parseConfig(raw, origin);
                                                    for (Cms.Site s : depotCfg.sites) {
                                                        if (s == null
                                                                || !s.searchable
                                                                || "live-only-placeholder"
                                                                        .equals(s.key)
                                                                || SourceController
                                                                        .isDedicatedConfigSite(s)
                                                                || AccountPanel
                                                                        .isLikelyConfigCenterSite(s)
                                                                || !SourceController.available(
                                                                        activity, depotCfg, s)) {
                                                            continue;
                                                        }
                                                        // Stamp each site with its owning depot
                                                        // spider so CspEngine loads the right JAR
                                                        // even when active config differs.
                                                        if (s.jar == null
                                                                || s.jar.trim().isEmpty()) {
                                                            s.jar = s.primaryJar(depotCfg);
                                                        }
                                                        s.key = "depot" + depotIndex + "::" + s.key;
                                                        s.group = depotName;
                                                        found.add(s);
                                                    }
                                                } catch (Throwable ignored) {
                                                }
                                                return found;
                                            }));
                        }
                        for (java.util.concurrent.Future<List<Cms.Site>> f : futures) {
                            try {
                                List<Cms.Site> batch =
                                        f.get(8L, java.util.concurrent.TimeUnit.SECONDS);
                                if (batch != null) extra.addAll(batch);
                            } catch (Throwable ignored) {
                                f.cancel(true);
                            }
                        }
                    } finally {
                        pool.shutdownNow();
                    }
                    synchronized (DEPOT_CACHE_LOCK) {
                        cachedDepotScopeKey = scopeKey;
                        cachedDepotExtraSites = extra;
                        cachedDepotLoadedAtMs = android.os.SystemClock.elapsedRealtime();
                    }
                    final List<Cms.Site> merged = mergeDepotSites(baseCopy, extra);
                    activity.ui.post(() -> onReady.onReady(merged));
                });
    }

    static List<String> collectSearchableGroups(List<Cms.Site> sites) {
        List<String> groups = new ArrayList<>();
        if (sites == null) return groups;
        for (Cms.Site site : sites) {
            if (site == null || !site.searchable) continue;
            String group = SourcePicker.siteGroup(site);
            if (!groups.contains(group)) groups.add(group);
        }
        return groups;
    }

    static List<Cms.Site> filterSitesByGroup(List<Cms.Site> sites, String group) {
        if (sites == null || sites.isEmpty()) return Collections.emptyList();
        if (group == null || group.trim().isEmpty()) return new ArrayList<>(sites);
        String target = group.trim();
        List<Cms.Site> filtered = new ArrayList<>();
        for (Cms.Site site : sites) {
            if (site == null) continue;
            if (target.equals(SourcePicker.siteGroup(site))) filtered.add(site);
        }
        return filtered;
    }

    static List<Cms.Site> filterSitesByScope(MainActivity a, List<Cms.Site> sites, String scope) {
        if (sites == null || sites.isEmpty()) return Collections.emptyList();
        if (scope == null || scope.trim().isEmpty()) return new ArrayList<>(sites);
        String target = scope.trim();
        if (TvSearchGroupStore.isCustomGroupScope(target)) {
            TvSearchGroupStore.State st = a != null ? TvSearchGroupStore.load(a) : null;
            return TvSearchGroupStore.filterSitesByScope(st, sites, target);
        }
        return filterSitesByGroup(sites, target);
    }

    private void refreshSearchModeButtons() {
        boolean isVod = activeSearchMode == PanSearchHub.MODE_SUBSCRIPTION;
        boolean isPan = activeSearchMode == PanSearchHub.MODE_PAN_SEARCH;
        if (vodModeBtn != null) {
            boolean vodFocused = vodModeBtn.hasFocus();
            vodModeBtn.setSelected(isVod);
            vodModeBtn.setTypeface(null, (isVod || vodFocused) ? Typeface.BOLD : Typeface.NORMAL);
            if (vodModeSpring != null) {
                if (!vodFocused) vodModeSpring.snapToFocusState(false);
                else vodModeSpring.refresh();
            }
            vodModeBtn.invalidate();
        }
        if (panModeBtn != null) {
            boolean panFocused = panModeBtn.hasFocus();
            panModeBtn.setSelected(isPan);
            panModeBtn.setTypeface(null, (isPan || panFocused) ? Typeface.BOLD : Typeface.NORMAL);
            if (panModeSpring != null) {
                if (!panFocused) panModeSpring.snapToFocusState(false);
                else panModeSpring.refresh();
            }
            panModeBtn.invalidate();
        }
        if (panConfigBtn != null) {
            panConfigBtn.setVisibility(isPan && !a.privateMode ? View.VISIBLE : View.GONE);
        }
        if (tvHeaderTitle != null && scopedSingleSite == null && submitted.isEmpty()) {
            String baseTitle = isPan ? "盘搜" : "探索与搜索";
            tvHeaderTitle.setText(a.privateMode ? (baseTitle + " · 隐私空间") : baseTitle);
        }
        if (tvHeaderMeta != null && scopedSingleSite == null && submitted.isEmpty()) {
            tvHeaderMeta.setText(isPan ? "盘搜模式" : "全源搜索");
        }
    }

    void refreshSearchContextForConfigChange() {
        if (closed || a == null || a.isFinishing() || a.switchingPrivacy) return;
        pageContext = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        resultConfig = a.config;
        resultPrivateMode = a.privateMode;
        searchMultiSourceRev = a.multiSourceRevision();
    }

    private void switchSearchMode(int nextMode) {
        int resolved =
                nextMode == PanSearchHub.MODE_PAN_SEARCH
                        ? PanSearchHub.MODE_PAN_SEARCH
                        : PanSearchHub.MODE_SUBSCRIPTION;
        if (activeSearchMode == resolved) {
            refreshSearchModeButtons();
            return;
        }
        cancelOnlineSuggestionWork();
        cancelWork();
        refreshSearchContextForConfigChange();
        ++searchSerial;
        activeSearchMode = resolved;
        PanSearchHub.setSearchMode(a, resolved);
        activeSearchGroup =
                resolved == PanSearchHub.MODE_PAN_SEARCH ? "" : TvSearchGroupStore.activeScope(a);
        activeFilter = "";
        refreshSearchModeButtons();
        List<Cms.Site> available = collectAvailableSearchSites();
        refreshGroupScopeButton(available);
        if (!submitted.isEmpty()) {
            executeSubmitSearch(
                    submitted,
                    false,
                    "",
                    false,
                    a.multiSourceRevision(),
                    ++searchSerial,
                    available);
        } else {
            if (status != null) {
                status.setText(
                        activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                                ? ("盘搜模式 · 当前可用 "
                                        + available.size()
                                        + " 个盘搜源（可点右上角「盘搜配置」添加 PanSou 或自定义接口）")
                                : ("订阅源搜索 · 当前可用 " + available.size() + " 个影视片源"));
            }
        }
    }

    void onPanSearchConfigChanged() {
        refreshSearchContextForConfigChange();
        List<Cms.Site> available = collectAvailableSearchSites();
        refreshGroupScopeButton(available);
        if (!submitted.isEmpty()) {
            executeSubmitSearch(
                    submitted,
                    false,
                    "",
                    false,
                    a.multiSourceRevision(),
                    ++searchSerial,
                    available);
        } else if (status != null) {
            status.setText(
                    activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                            ? ("盘搜配置已更新 · 当前可用 " + available.size() + " 个盘搜源")
                            : ("配置已更新 · 当前可用 " + available.size() + " 个影视片源"));
        }
    }

    private String noSearchSourcesMessage() {
        if (activeSearchMode == PanSearchHub.MODE_PAN_SEARCH) {
            return "暂无可用盘搜源，请点击右上角「盘搜配置」添加 PanSou 地址、自定义接口，或导入含盘搜站点的订阅源。";
        }
        if (TvSearchGroupStore.isCustomGroupScope(activeSearchGroup)) {
            TvSearchGroupStore.State st = TvSearchGroupStore.load(a);
            TvSearchGroupStore.SearchGroup g = st.findByScope(activeSearchGroup);
            String gName = g != null ? g.name : "当前分组";
            return excludedBySourceCheck > 0
                    ? ("搜索分组「"
                            + gName
                            + "」的 "
                            + excludedBySourceCheck
                            + " 条线路均已跳过，可在「设置 → 片源与直播 → 搜索源核验」恢复。")
                    : ("搜索分组「" + gName + "」中暂无可用站点线路，请点击上方分组按钮勾选线路或切换为全部分组。");
        }
        return excludedBySourceCheck > 0
                ? "本组的 " + excludedBySourceCheck + " 个源均已跳过，可在「设置 → 片源与直播 → 搜索源核验」恢复。"
                : "没有可搜索来源，请先导入配置并启用来源扩展。";
    }

    private List<Cms.Site> collectAvailableSearchSites() {
        List<Cms.Site> baseSubscriptionSites = new ArrayList<>();
        if (a.config != null) {
            for (Cms.Site site : SourcePreferences.prioritized(a, a.config.sites)) {
                if (TvSourceCheck.eligible(a, site)) {
                    baseSubscriptionSites.add(site);
                }
            }
        }
        final String selected = a.prefs.getString(Prefs.SELECTED_SITE, "");
        final String preferredRaw = a.prefs.getString(Prefs.PREFERRED_SITE, "");
        Collections.sort(
                baseSubscriptionSites,
                (x, y) ->
                        Boolean.compare(
                                !(SourcePreferences.matchesPreferredValue(preferredRaw, x)
                                        || x.key.equals(selected)),
                                !(SourcePreferences.matchesPreferredValue(preferredRaw, y)
                                        || y.key.equals(selected))));
        if (scopedSingleSite != null) {
            return baseSubscriptionSites;
        }
        if (activeSearchMode == PanSearchHub.MODE_SUBSCRIPTION
                && TvSearchGroupStore.isCustomGroupScope(activeSearchGroup)) {
            // Preserve custom-grouped sites (including any pan-search site explicitly added to the
            // custom group) before filterSitesByScope isolates strictly to group members.
            return baseSubscriptionSites;
        }
        if (activeSearchMode == PanSearchHub.MODE_PAN_SEARCH) {
            List<Cms.Site> allPan =
                    PanSearchHub.partitionSitesForMode(
                            a, baseSubscriptionSites, PanSearchHub.MODE_PAN_SEARCH);
            if (!activeSearchGroup.isEmpty()
                    && !SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup)) {
                List<Cms.Site> scoped = filterSitesByScope(a, allPan, activeSearchGroup);
                if (!scoped.isEmpty()) return scoped;
            }
            return allPan;
        }
        return PanSearchHub.partitionSitesForMode(a, baseSubscriptionSites, activeSearchMode);
    }

    private void refreshGroupScopeButton(List<Cms.Site> allAvailable) {
        if (groupScopeBtn == null) return;
        if (scopedSingleSite != null) {
            groupScopeBtn.setVisibility(View.VISIBLE);
            String label =
                    scopedSingleSite.name != null && !scopedSingleSite.name.trim().isEmpty()
                            ? scopedSingleSite.name.trim()
                            : scopedSingleSite.key;
            groupScopeBtn.setText("单源：" + label);
            TvUiIcon.attach(a, groupScopeBtn, null, TvUiIcon.Kind.CHEVRON_DOWN, 10, 4);
            if (groupScopeSpring != null) {
                groupScopeSpring.refresh();
            } else if (!groupScopeBtn.hasFocus()
                    && groupScopeBtn.getBackground() instanceof GradientDrawable) {
                GradientDrawable gbg = (GradientDrawable) groupScopeBtn.getBackground();
                gbg.setColor(BG_FILTER_SELECTED);
                gbg.setStroke(Math.max(1, a.dp(1)), BORDER_FILTER_SELECTED);
            }
            return;
        }
        TvSearchGroupStore.State groupState = TvSearchGroupStore.load(a);
        List<String> groups = collectSearchableGroups(allAvailable);
        boolean multiDepots = hasMultipleDepots(a.config);
        boolean allDepotsSelected = SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup);
        boolean customSelected = TvSearchGroupStore.isCustomGroupScope(activeSearchGroup);
        TvSearchGroupStore.SearchGroup activeCustomGroup =
                customSelected ? groupState.findByScope(activeSearchGroup) : null;
        if (allDepotsSelected && !multiDepots) {
            activeSearchGroup = "";
            allDepotsSelected = false;
        } else if (customSelected && activeCustomGroup == null) {
            activeSearchGroup = "";
            customSelected = false;
        } else if (!allDepotsSelected
                && !customSelected
                && !activeSearchGroup.isEmpty()
                && !groups.contains(activeSearchGroup)) {
            activeSearchGroup = "";
        }
        boolean allowCustomGroupManager =
                activeSearchMode == PanSearchHub.MODE_SUBSCRIPTION || !activeSearchGroup.isEmpty();
        if (!allowCustomGroupManager && groups.size() < 2 && !multiDepots) {
            activeSearchGroup = "";
            groupScopeBtn.setVisibility(View.GONE);
            return;
        }
        groupScopeBtn.setVisibility(View.VISIBLE);
        String scopeBtnText =
                allDepotsSelected
                        ? ("全部子仓(" + depotCount(a.config) + ")")
                        : (customSelected && activeCustomGroup != null
                                ? ("分组：" + activeCustomGroup.name)
                                : (activeSearchGroup.isEmpty()
                                        ? "全部分组"
                                        : ("分组：" + activeSearchGroup)));
        groupScopeBtn.setText(scopeBtnText);
        groupScopeBtn.setContentDescription(scopeBtnText);
        TvUiIcon.attach(a, groupScopeBtn, null, TvUiIcon.Kind.CHEVRON_DOWN, 10, 4);
        if (groupScopeSpring != null) {
            groupScopeSpring.refresh();
        } else if (!groupScopeBtn.hasFocus()
                && groupScopeBtn.getBackground() instanceof GradientDrawable) {
            GradientDrawable gbg = (GradientDrawable) groupScopeBtn.getBackground();
            boolean filteredGroup = !activeSearchGroup.isEmpty();
            gbg.setColor(filteredGroup ? BG_FILTER_SELECTED : BG_FILTER);
            gbg.setStroke(
                    filteredGroup ? Math.max(1, a.dp(1)) : 0,
                    filteredGroup ? BORDER_FILTER_SELECTED : Color.TRANSPARENT);
        }
    }

    private boolean isExactSearchEnabled() {
        return a != null
                && a.prefs != null
                && a.prefs.getBoolean(Prefs.TV_SEARCH_EXACT_MATCH, false);
    }

    private void refreshExactMatchButton() {
        if (exactMatchBtn == null) return;
        boolean exact = isExactSearchEnabled();
        exactMatchBtn.setText(exact ? "精准匹配" : "宽松匹配");
        exactMatchBtn.setContentDescription(exact ? "精准匹配：仅显示片名包含关键词的结果" : "宽松匹配：按相关度排序，支持演员与模糊搜索");
        if (exactMatchSpring != null) {
            exactMatchSpring.refresh();
        } else if (!exactMatchBtn.hasFocus()
                && exactMatchBtn.getBackground() instanceof GradientDrawable) {
            GradientDrawable ebg = (GradientDrawable) exactMatchBtn.getBackground();
            ebg.setColor(exact ? BG_FILTER_SELECTED : BG_FILTER);
            ebg.setStroke(
                    exact ? Math.max(1, a.dp(1)) : 0,
                    exact ? BORDER_FILTER_SELECTED : Color.TRANSPARENT);
        }
    }

    private void toggleExactSearchMatch() {
        if (!current() || a.prefs == null) return;
        boolean next = !isExactSearchEnabled();
        a.prefs.edit().putBoolean(Prefs.TV_SEARCH_EXACT_MATCH, next).apply();
        refreshExactMatchButton();
        a.toast(next ? "已开启精准匹配（仅保留片名包含关键词）" : "已切换宽松匹配（类似 TVBox / OK影视）");
        if (!submitted.isEmpty()) {
            submitInternal(false, activeFilter, false);
        }
    }

    private void chooseSearchGroup() {
        if (!current()) return;
        final List<Cms.Site> allAvailable = collectAvailableSearchSites();
        final List<String> groups = collectSearchableGroups(allAvailable);
        final boolean multiDepots = hasMultipleDepots(a.config);
        final boolean allowCustomManager = activeSearchMode == PanSearchHub.MODE_SUBSCRIPTION;
        final TvSearchGroupStore.State customState = TvSearchGroupStore.load(a);
        if (scopedSingleSite == null && !allowCustomManager && groups.size() < 2 && !multiDepots) {
            a.toast("当前只有一个片源分组");
            return;
        }
        List<String> optionLabels = new ArrayList<>();
        final List<String> optionValues = new ArrayList<>();
        final String SINGLE_SITE_SENTINEL = "__single_site__";
        final String MANAGE_GROUPS_SENTINEL = "__manage_search_groups__";
        if (scopedSingleSite != null) {
            optionLabels.add("● 仅搜索当前源：" + scopedSingleSite.name);
            optionValues.add(SINGLE_SITE_SENTINEL);
        }
        List<Cms.Site> included =
                a.tvSourceCheck.included(a.config, allAvailable, TvSourceCheck.skipped(a.prefs));
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Cms.Site site : included) {
            String group = SourcePicker.siteGroup(site);
            Integer n = counts.get(group);
            counts.put(group, n == null ? 1 : n + 1);
        }
        optionLabels.add(
                (scopedSingleSite == null && activeSearchGroup.isEmpty() ? "● " : "")
                        + "当前仓库全部分组（"
                        + included.size()
                        + " 个参与搜索）");
        optionValues.add("");
        if (multiDepots) {
            optionLabels.add(
                    (scopedSingleSite == null && SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup)
                                    ? "● "
                                    : "")
                            + "全部子仓合并搜索（共 "
                            + depotCount(a.config)
                            + " 仓 · 同片归并）");
            optionValues.add(SEARCH_SCOPE_ALL_DEPOTS);
        }
        if (allowCustomManager && !customState.groups.isEmpty()) {
            for (TvSearchGroupStore.SearchGroup cg : customState.groups) {
                int activeCnt = TvSearchGroupStore.countActiveMembers(included, cg);
                String tok = cg.scopeToken();
                optionLabels.add(
                        (scopedSingleSite == null && tok.equals(activeSearchGroup) ? "● " : "")
                                + "★ "
                                + cg.name
                                + "（"
                                + activeCnt
                                + " / "
                                + cg.siteKeys.size()
                                + "）");
                optionValues.add(tok);
            }
        }
        if (allowCustomManager) {
            optionLabels.add("⚙ 管理搜索分组（新建 / 勾选站点线路）…");
            optionValues.add(MANAGE_GROUPS_SENTINEL);
        }
        if (groups.size() >= 2) {
            for (int i = 0; i < groups.size(); i++) {
                String g = groups.get(i);
                Integer count = counts.get(g);
                optionLabels.add(
                        (scopedSingleSite == null && g.equals(activeSearchGroup) ? "● " : "")
                                + g
                                + "（"
                                + (count == null ? 0 : count)
                                + "）");
                optionValues.add(g);
            }
        }
        new AppDialog.Builder(a)
                .setTitle("选择搜索范围")
                .setItems(
                        optionLabels.toArray(new String[0]),
                        (d, which) -> {
                            if (which < 0 || which >= optionValues.size()) return;
                            String nextGroup = optionValues.get(which);
                            if (SINGLE_SITE_SENTINEL.equals(nextGroup)) return;
                            if (MANAGE_GROUPS_SENTINEL.equals(nextGroup)) {
                                TvSearchGroupDialog.show(
                                        a,
                                        () -> {
                                            if (!current()) return;
                                            scopedSingleSite = null;
                                            activeSearchGroup = TvSearchGroupStore.activeScope(a);
                                            List<Cms.Site> refreshed =
                                                    collectAvailableSearchSites();
                                            refreshGroupScopeButton(refreshed);
                                            if (!submitted.isEmpty()) {
                                                submitInternal(false, "", false);
                                            }
                                        });
                                return;
                            }
                            boolean wasSingle = scopedSingleSite != null;
                            scopedSingleSite = null;
                            if (allowCustomManager) {
                                TvSearchGroupStore.setActiveScope(a, nextGroup);
                            }
                            if (!wasSingle && nextGroup.equals(activeSearchGroup)) return;
                            activeSearchGroup = nextGroup;
                            refreshGroupScopeButton(allAvailable);
                            if (!submitted.isEmpty()) {
                                submitInternal(false, "", false);
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    void submit(boolean remember) {
        submitInternal(remember, "", false);
    }

    void submitInternal(boolean remember, String preserveFilter, boolean focusFirstOnResult) {
        if (!current() || keyboard == null) return;
        final long revision = a.multiSourceRevision();
        if (imeDraft.composing()) {
            a.toast("请先在输入法确认组词");
            return;
        }
        if (pendingSearch != null) {
            a.ui.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        final String typed = keyboard.query().trim();
        final String rawQuery = effectiveSearchTerm(remember);
        boolean hasPrediction = !predictedTitle.isEmpty() && typed.equals(predictedFor);
        boolean hasOnlineCache =
                !a.privateMode && !TvOnlineSuggest.peekCachedDetailed(typed, false).isEmpty();
        if (shouldResolveOnlineBeforeExplicitSubmit(
                a.isTvDevice(),
                remember,
                a.privateMode,
                keyboard.composition(),
                keyboard.committed(),
                hasFullSyllableCandidate(keyboard.composition(), keyboard.candidates()),
                hasPrediction,
                hasOnlineCache)) {
            cancelOnlineSuggestionWork();
            final int sugTicket = suggestionSerial;
            final int onlineTicket = onlineSuggestSerial;
            final int serial = ++searchSerial;
            cancelWork();
            if (status != null) status.setText("正在联想片名「" + typed + "」…");
            if (tvHeaderTitle != null) tvHeaderTitle.setText("正在联想「" + typed + "」");
            final PhoneticSearchIndex index = a.phonetic;
            final List<String> recentTitles = history();
            try {
                onlineSuggestWork =
                        TvOnlineSuggest.submit(
                                () -> {
                                    if (a.privateMode || Thread.currentThread().isInterrupted()) {
                                        return;
                                    }
                                    final TvOnlineSuggest.Result online =
                                            TvOnlineSuggest.fetchDetailed(typed, false, index, 8);
                                    final List<String> localValues =
                                            index == null
                                                    ? Collections.<String>emptyList()
                                                    : index.suggestTitles(
                                                            typed, 8, true, recentTitles);
                                    final List<String> merged =
                                            online.isEmpty()
                                                    ? localValues
                                                    : TvOnlineSuggest.mergeDetailedSuggestions(
                                                            online, localValues, typed, index, 8);
                                    final String strongMerged =
                                            TvOnlineSuggest.selectAutoPrediction(
                                                    merged, typed, index, false, !online.isEmpty());
                                    a.ui.post(
                                            () -> {
                                                if (!current()
                                                        || serial != searchSerial
                                                        || a.privateMode
                                                        || keyboard == null
                                                        || !typed.equals(keyboard.query().trim())) {
                                                    return;
                                                }
                                                if (!merged.isEmpty()
                                                        && acceptsOnlineTitleSuggestions(
                                                                sugTicket, onlineTicket, typed)) {
                                                    applyTitleSuggestionResults(
                                                            sugTicket,
                                                            typed,
                                                            merged,
                                                            strongMerged,
                                                            true,
                                                            true);
                                                }
                                                predictedFor = typed;
                                                predictedTitle = strongMerged;
                                                String resolved =
                                                        strongMerged.isEmpty()
                                                                ? typed
                                                                : strongMerged;
                                                executeSubmitSearch(
                                                        resolved,
                                                        remember,
                                                        preserveFilter,
                                                        focusFirstOnResult,
                                                        a.multiSourceRevision(),
                                                        serial);
                                            });
                                });
                return;
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                onlineSuggestWork = null;
            }
        }
        if (remember) {
            cancelOnlineSuggestionWork();
        }
        if (TvSearchMatcher.isBlankQuery(rawQuery)) {
            submitted = "";
            pendingPaginationFocus = false;
            updateResultHeader();
            if (status != null) status.setText("请先输入片名；空关键词不会发起网络搜索。");
            showHistory();
            if (tvLeftCollapsed) expandLeftPanel(true);
            return;
        }
        executeSubmitSearch(
                rawQuery.trim(), remember, preserveFilter, focusFirstOnResult, revision, -1);
    }

    private void executeSubmitSearch(
            String query,
            boolean remember,
            String preserveFilter,
            boolean focusFirstOnResult,
            long revision,
            int existingSerial) {
        executeSubmitSearch(
                query,
                remember,
                preserveFilter,
                focusFirstOnResult,
                revision,
                existingSerial,
                null);
    }

    private void executeSubmitSearch(
            String query,
            boolean remember,
            String preserveFilter,
            boolean focusFirstOnResult,
            long revision,
            int existingSerial,
            List<Cms.Site> precomputedAvailable) {
        if (!current() || keyboard == null) return;
        if (existingSerial < 0
                && a.isTvDevice()
                && remember
                && coordinator != null
                && query.equals(submitted)
                && revision == searchMultiSourceRev
                && resultConfig == a.config
                && resultPrivateMode == a.privateMode
                && pageContext != null
                && pageContext.matches(a.config, a.privateMode, a.engineEpoch)) {
            saveHistory(query);
            focusNewResults = true;
            focusRightPaneForSearch();
            scheduleRender(true);
            return;
        }
        searchMultiSourceRev = revision;
        cache = null;
        cancelWork();
        restoringResults = false;
        pendingPaginationFocus = false;
        resumeSyncNeeded = false;
        resumeResultsSyncNeeded = false;
        boolean autoCollapseLeft =
                shouldAutoCollapseLeftPanelOnSubmit(
                        a.isTvDevice(), remember, focusFirstOnResult, true);
        focusNewResults = focusFirstOnResult || autoCollapseLeft;
        submitted = query;
        PluginDialogStyler.watch(a);
        resultConfig = a.config;
        resultPrivateMode = a.privateMode;
        resultTime = System.currentTimeMillis();
        if (remember) saveHistory(query);
        if (coordinator != null) coordinator.close();
        results.clear();
        clearCards();
        displayed.clear();
        displayedItems.clear();
        deferredRerankPending = false;
        finished = failed = timedOut = busy = matched = 0;
        filterButtons.clear();
        filterBgs.clear();
        filterSprings.clear();
        filterNames.clear();
        renderedFilterLabels.clear();
        renderedFilterStates.clear();
        globalBudgetCapped = false;
        cacheDirty = false;
        lastCacheSnapshotMs = 0L;
        searchStartedMs = android.os.SystemClock.elapsedRealtime();
        totalRenderUiMs = 0L;
        maxRenderUiMs = 0L;
        peakRetainedVideos = 0;
        peakInFlightImages = 0;
        searchSourceArrivals = 0;
        sourceCount = 0;
        lastAllCountKey = "";
        lastAllCountValue = 0;
        lastAllRankedHits = null;
        if (sourceFilters != null) sourceFilters.removeAllViews();
        sourcePicker = null;
        pinnedSource = "";
        shownLimit = 24;
        searchSites.clear();
        sourceScroll.clear();
        sourceFocus.clear();
        sourceLimits.clear();
        sourceScrollPos.clear();
        sourceScrollOffset.clear();

        final int serial = existingSerial >= 0 ? existingSerial : ++searchSerial;
        if (scopedSingleSite != null) {
            List<Cms.Site> single = Collections.singletonList(scopedSingleSite);
            refreshGroupScopeButton(single);
            launchSearchWithCandidateSites(single, query, serial, preserveFilter, autoCollapseLeft);
            return;
        }
        List<Cms.Site> allAvailable =
                precomputedAvailable != null ? precomputedAvailable : collectAvailableSearchSites();
        refreshGroupScopeButton(allAvailable);
        if (SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup) && hasMultipleDepots(a.config)) {
            if (status != null) {
                status.setText("正在汇集全部 " + depotCount(a.config) + " 个子仓站点…");
            }
            if (a.isTvDevice()) {
                showingTvLiveSuggestions = false;
                if (tvRecentScroll != null) tvRecentScroll.setVisibility(View.GONE);
                if (tvRecentContainer != null) tvRecentContainer.setVisibility(View.GONE);
                if (tvResultAdapter != null) tvResultAdapter.clearAll();
                if (tvResultRecycler != null) tvResultRecycler.setVisibility(View.GONE);
            } else {
                resetGrid();
            }
            loadAllDepotSearchSitesAsync(
                    a,
                    allAvailable,
                    mergedSites -> {
                        if (!current() || serial != searchSerial) return;
                        List<Cms.Site> modeFiltered =
                                PanSearchHub.partitionSitesForMode(
                                        a, mergedSites, activeSearchMode);
                        launchSearchWithCandidateSites(
                                modeFiltered, query, serial, preserveFilter, autoCollapseLeft);
                    });
            return;
        }
        List<Cms.Site> groupSites = filterSitesByScope(a, allAvailable, activeSearchGroup);
        if (activeSearchMode == PanSearchHub.MODE_PAN_SEARCH
                && groupSites.isEmpty()
                && !allAvailable.isEmpty()) {
            groupSites = allAvailable;
        }
        launchSearchWithCandidateSites(groupSites, query, serial, preserveFilter, autoCollapseLeft);
    }

    private void launchSearchWithCandidateSites(
            List<Cms.Site> candidateSites,
            String query,
            int serial,
            String preserveFilter,
            boolean autoCollapseLeft) {
        List<Cms.Site> deduped = deduplicateSearchSites(a.config, candidateSites);
        List<Cms.Site> sources =
                (a.isTvDevice() && scopedSingleSite == null)
                        ? a.tvSourceCheck.included(
                                a.config, deduped, TvSourceCheck.skipped(a.prefs))
                        : deduped;
        excludedBySourceCheck = deduped.size() - sources.size();
        final int total = sources.size();
        sourceCount = total;
        searchSites.clear();
        searchSites.addAll(sources);

        activeFilter = "";
        if (preserveFilter != null && !preserveFilter.isEmpty()) {
            for (Cms.Site s : sources) {
                if (preserveFilter.equals(s.key)) {
                    activeFilter = preserveFilter;
                    break;
                }
            }
        }

        if (a.isTvDevice()) {
            showingTvLiveSuggestions = false;
            if (tvRecentScroll != null) tvRecentScroll.setVisibility(View.GONE);
            if (tvRecentContainer != null) tvRecentContainer.setVisibility(View.GONE);
            if (tvResultAdapter != null) tvResultAdapter.clearAll();
            if (tvResultRecycler != null) tvResultRecycler.setVisibility(View.GONE);
            syncFilterBarVisibility();
        } else {
            resetGrid();
        }
        updateResultHeader();
        renderFilters();
        if (total == 0) {
            if (status != null) status.setText(noSearchSourcesMessage());
            renderResults();
            return;
        }
        if (status != null) {
            String humanScope =
                    activeSearchGroup.isEmpty()
                            ? ""
                            : TvSearchGroupStore.formatScopeLabel(
                                    TvSearchGroupStore.load(a), activeSearchGroup);
            if (humanScope.startsWith("分组：")) {
                humanScope = humanScope.substring("分组：".length());
            }
            status.setText(
                    SEARCH_SCOPE_ALL_DEPOTS.equals(activeSearchGroup)
                            ? ("正在跨仓搜索全部 " + total + " 个来源…")
                            : (activeSearchGroup.isEmpty()
                                    ? ("正在搜索全部 " + total + " 个来源…")
                                    : ("正在搜索「" + humanScope + "」分组 " + total + " 个来源…")));
        }
        renderResults();
        if (autoCollapseLeft) {
            focusRightPaneForSearch();
        }
        userMovedRightPaneFocus = false;

        startSources(sources, query, serial);
    }

    void startSources(List<Cms.Site> sources, String query, int serial) {
        final TvSearchContext context = pageContext;
        if (!current()
                || serial != searchSerial
                || context == null
                || !context.matches(a.config, a.privateMode, a.engineEpoch)) return;
        final TvSearchBudget.BatchHandoff batches = new TvSearchBudget.BatchHandoff();
        if (activeBatchHandoff != null) activeBatchHandoff.close();
        activeBatchHandoff = batches;
        final int total = sourceCount;
        final boolean lowRam = isLowRamTv();
        final boolean tvDevice = a.isTvDevice();
        final int globalCap = TvSearchBudget.globalCap(tvDevice, lowRam);
        final int initialPerSource = TvSearchBudget.initialPerSourceCap(total, tvDevice, lowRam);
        int effectiveThreads =
                computeRuntimeSearchThreads(
                        a,
                        a.prefs.getInt(Prefs.SEARCH_THREADS, tvDevice ? 8 : 6),
                        tvDevice,
                        lowRam);
        SearchCoordinator.onLowMemoryHook =
                () -> {
                    trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
                    ImmersivePoster.trimMemory(
                            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
                };
        SearchCoordinator.configureMaxPoolThreads(tvDevice ? (lowRam ? 12 : 16) : 16);
        SearchCoordinator.configureThreads(effectiveThreads);
        long rawSearchTimeoutMs =
                Prefs.clampSearchTimeoutSeconds(a.prefs.getInt(Prefs.SEARCH_TIMEOUT, 20)) * 1000L;
        boolean hasManagedPanSite = activeSearchMode == PanSearchHub.MODE_PAN_SEARCH;
        if (!hasManagedPanSite) {
            for (Cms.Site s : sources) {
                if (PanSearchHub.isManagedSite(s)) {
                    hasManagedPanSite = true;
                    break;
                }
            }
        }
        long effectiveSearchTimeoutMs =
                hasManagedPanSite
                        ? Math.max(15_000L, rawSearchTimeoutMs)
                        : (total >= 200
                                ? Math.min(3500L, rawSearchTimeoutMs)
                                : total >= 40
                                        ? Math.min(4500L, rawSearchTimeoutMs)
                                        : (sources.size() > 3
                                                ? Math.min(6000L, rawSearchTimeoutMs)
                                                : rawSearchTimeoutMs));
        long effectiveSessionMs =
                SearchCoordinator.computeSessionTimeoutMs(
                        sources.size(), effectiveSearchTimeoutMs, effectiveThreads);
        final java.util.concurrent.ConcurrentHashMap<String, Long> latency =
                new java.util.concurrent.ConcurrentHashMap<>();
        String preferredSearchSite =
                activeFilter.isEmpty() ? a.prefs.getString(Prefs.SELECTED_SITE, "") : activeFilter;
        if (tvDevice) {
            a.tvSourceCheck.loadPersistedTimings(a.prefs, a.config, a.privateMode);
        }
        final List<Cms.Site> tieredSources = tvDevice ? tierColdSearchSites(a, sources) : sources;
        final List<Cms.Site> dispatchOrder =
                tvDevice
                        ? a.tvSourceCheck.prioritizeSearch(
                                a.config,
                                a.privateMode,
                                a.engineEpoch,
                                tieredSources,
                                preferredSearchSite,
                                android.os.SystemClock.elapsedRealtime())
                        : sources;
        final SearchCoordinator[] sessionOwner = new SearchCoordinator[1];
        sessionOwner[0] =
                new SearchCoordinator(
                        (site, keyword) -> {
                            long started = android.os.SystemClock.elapsedRealtime();
                            try {
                                return firstPage(context, site, query, batches, initialPerSource);
                            } finally {
                                latency.put(
                                        site.key,
                                        1L + android.os.SystemClock.elapsedRealtime() - started);
                            }
                        },
                        (site, videos, outcome) ->
                                a.ui.post(
                                        () -> {
                                            boolean valid =
                                                    current()
                                                            && serial == searchSerial
                                                            && context.matches(
                                                                    a.config,
                                                                    a.privateMode,
                                                                    a.engineEpoch)
                                                            && resultConfig == a.config
                                                            && resultPrivateMode == a.privateMode
                                                            && a.isSiteEnabledInMultiSource(
                                                                    site.key);
                                            boolean accept =
                                                    valid
                                                            && (outcome
                                                                            == SearchCoordinator
                                                                                    .Outcome.RESULT
                                                                    || outcome
                                                                            == SearchCoordinator
                                                                                    .Outcome.EMPTY);
                                            TvSearchPages pages = batches.take(site.key, accept);
                                            if (!valid) {
                                                batches.close();
                                                if (activeBatchHandoff == batches) {
                                                    activeBatchHandoff = null;
                                                }
                                                return;
                                            }
                                            if (tvDevice) {
                                                Long ms = latency.remove(site.key);
                                                a.tvSourceCheck.recordSearchTiming(
                                                        site,
                                                        outcome,
                                                        ms == null ? 0L : ms.longValue(),
                                                        android.os.SystemClock.elapsedRealtime());
                                                if (finished == 0
                                                        || (finished + 1) % 15 == 0
                                                        || finished + 1 >= sourceCount) {
                                                    a.tvSourceCheck.savePersistedTimings(
                                                            a.prefs, a.config, a.privateMode);
                                                }
                                            }
                                            boolean firstRelevantBatch =
                                                    tvDevice
                                                            && (activeFilter.isEmpty()
                                                                    ? matched == 0
                                                                    : activeFilter.equals(
                                                                            site.key));
                                            List<Cms.Video> retained =
                                                    pages != null ? pages.videos : videos;
                                            learnSearchTitlesDeferred(retained);
                                            SearchCoordinator.Outcome effectiveOutcome = outcome;
                                            if (outcome == SearchCoordinator.Outcome.RESULT
                                                    && (retained == null || retained.isEmpty())) {
                                                effectiveOutcome = SearchCoordinator.Outcome.EMPTY;
                                            }
                                            SourceResult source =
                                                    new SourceResult(
                                                            site,
                                                            retained == null
                                                                    ? Collections.emptyList()
                                                                    : retained,
                                                            effectiveOutcome,
                                                            pages);
                                            results.put(site.key, source);
                                            boolean evicted =
                                                    TvSearchBudget.enforceGlobalResultsCapByItems(
                                                            results,
                                                            activeFilter,
                                                            site.key,
                                                            protectedBudgetItems(),
                                                            globalCap);
                                            SourceResult storedSource = results.get(site.key);
                                            if (evicted
                                                    || (storedSource != null
                                                            && storedSource.pages != null
                                                            && storedSource.pages.hasMore())) {
                                                globalBudgetCapped = true;
                                            }
                                            if (evicted) pruneEvictedCards();
                                            finished++;
                                            searchSourceArrivals++;
                                            if (effectiveOutcome == SearchCoordinator.Outcome.RESULT
                                                    && !source.videos.isEmpty()) {
                                                matched++;
                                            }
                                            if (effectiveOutcome
                                                    == SearchCoordinator.Outcome.FAILED) failed++;
                                            if (effectiveOutcome
                                                    == SearchCoordinator.Outcome.TIMEOUT)
                                                timedOut++;
                                            if (effectiveOutcome == SearchCoordinator.Outcome.BUSY)
                                                busy++;
                                            int retainedNow = retainedVideoCount();
                                            if (retainedNow > peakRetainedVideos) {
                                                peakRetainedVideos = retainedNow;
                                            }
                                            int imgInFlight = ImageLoader.inFlightCount();
                                            if (imgInFlight > peakInFlightImages) {
                                                peakInFlightImages = imgInFlight;
                                            }
                                            cacheDirty = true;
                                            if (finished >= total || evicted) {
                                                maybeCacheResults(true);
                                                updateStatus(total);
                                            }
                                            scheduleRender(
                                                    firstRelevantBatch && !source.videos.isEmpty());
                                            if (finished >= total) {
                                                batches.close();
                                                if (activeBatchHandoff == batches) {
                                                    activeBatchHandoff = null;
                                                }
                                                if (coordinator == sessionOwner[0]) {
                                                    coordinator.close();
                                                    coordinator = null;
                                                }
                                                if (!a.privateMode) {
                                                    long elapsed =
                                                            Math.max(
                                                                    0L,
                                                                    android.os.SystemClock
                                                                                    .elapsedRealtime()
                                                                            - searchStartedMs);
                                                    AppLog.i(
                                                            "SearchDiag",
                                                            "done serial="
                                                                    + serial
                                                                    + " sources="
                                                                    + total
                                                                    + " matched="
                                                                    + matched
                                                                    + " failed="
                                                                    + failed
                                                                    + " timeout="
                                                                    + timedOut
                                                                    + " busy="
                                                                    + busy
                                                                    + " retained="
                                                                    + peakRetainedVideos
                                                                    + " capped="
                                                                    + globalBudgetCapped
                                                                    + " uiMaxMs="
                                                                    + maxRenderUiMs
                                                                    + " imgPeak="
                                                                    + peakInFlightImages
                                                                    + " elapsedMs="
                                                                    + elapsed);
                                                }
                                            }
                                        }),
                        effectiveSearchTimeoutMs,
                        effectiveSessionMs,
                        tvDevice ? TvSearchPages.MAX_RESULTS : 24);
        coordinator = sessionOwner[0];
        coordinator.start(dispatchOrder, query);
    }

    List<Cms.Video> searchSource(Cms.Site site, String query) throws Exception {
        return SearchVariants.runVideos(
                query,
                Collections.singletonList(query),
                TvSearchMatcher.tvBoxSearchMatcher(query, isExactSearchEnabled()),
                term -> {
                    try {
                        return Cms.listing(a.engine(site).search(term, 1)).videos;
                    } catch (com.pilipala.catpaw.CatPawHost.DrpySourceException error) {
                        if ("drpy_verification_required".equals(error.code))
                            throw new SearchCoordinator.VerificationRequiredException();
                        throw error;
                    }
                });
    }

    List<Cms.Video> firstPage(
            TvSearchContext context,
            Cms.Site site,
            String query,
            TvSearchBudget.BatchHandoff batches,
            int maxRetained)
            throws Exception {
        if (!a.isTvDevice()) {
            List<Cms.Video> raw = searchSource(site, query);
            if (raw.size() <= maxRetained) return raw;
            return Collections.unmodifiableList(
                    new ArrayList<>(raw.subList(0, Math.max(0, maxRetained))));
        }
        boolean effectiveExact =
                activeSearchMode != PanSearchHub.MODE_PAN_SEARCH
                        && !PanSearchHub.isManagedSite(site)
                        && isExactSearchEnabled();
        TvSearchPages pages =
                TvSearchPages.firstVideos(
                        query,
                        Collections.singletonList(query),
                        TvSearchMatcher.tvBoxSearchMatcher(query, effectiveExact),
                        (term, page) -> fetchSearchPage(context, site, term, page),
                        maxRetained,
                        0);
        if (!batches.put(site.key, pages)) {
            return Collections.emptyList();
        }
        return pages.videos;
    }

    Cms.Listing fetchSearchPage(TvSearchContext context, Cms.Site site, String term, int page)
            throws Exception {
        try {
            return TvNativeCheckClient.fetchPage(a, context, site, term, page);
        } catch (com.pilipala.catpaw.CatPawHost.DrpySourceException error) {
            if ("drpy_verification_required".equals(error.code))
                throw new SearchCoordinator.VerificationRequiredException();
            throw error;
        }
    }

    static boolean isAllTabBudgetExhausted(
            String activeFilter,
            int displayedCount,
            int retainedCount,
            int availableCount,
            int shownLimit,
            int globalCap) {
        if (activeFilter != null && !activeFilter.isEmpty()) return false;
        if (globalCap <= 0) return false;
        if (displayedCount >= globalCap) return true;
        return retainedCount >= globalCap && availableCount <= shownLimit;
    }

    static SourceResult selectNextPageSource(
            Map<String, SourceResult> results,
            String activeFilter,
            int displayedCount,
            int retainedCount,
            int availableCount,
            int shownLimit,
            int globalCap) {
        if (results == null || results.isEmpty()) return null;
        if (isAllTabBudgetExhausted(
                activeFilter,
                displayedCount,
                retainedCount,
                availableCount,
                shownLimit,
                globalCap)) {
            return null;
        }
        String filter = activeFilter == null ? "" : activeFilter;
        for (SourceResult result : results.values()) {
            if (result != null
                    && (filter.isEmpty() || filter.equals(result.site.key))
                    && result.pages != null
                    && result.pages.hasMore()) {
                return result;
            }
        }
        return null;
    }

    SourceResult nextPageSource() {
        return nextPageSource(collectCurrentRankedHits().size());
    }

    private SourceResult nextPageSource(int availableCount) {
        int globalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv());
        return selectNextPageSource(
                results,
                activeFilter,
                displayed.size(),
                retainedVideoCount(),
                availableCount,
                shownLimit,
                globalCap);
    }

    private boolean isCurrentAllTabBudgetExhausted(int availableCount) {
        int globalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv());
        return isAllTabBudgetExhausted(
                activeFilter,
                displayed.size(),
                retainedVideoCount(),
                availableCount,
                shownLimit,
                globalCap);
    }

    private List<TvSearchBudget.ProtectedItem> protectedBudgetItems() {
        List<TvSearchBudget.ProtectedItem> items = new ArrayList<>(displayedItems.size() + 2);
        items.addAll(displayedItems);
        String wallFocused = focusedTag(tvResultRecycler);
        addFocusedProtectedItem(items, wallFocused);
        String savedFocused = sourceFocus.get(activeFilter);
        if (savedFocused != null && !savedFocused.equals(wallFocused)) {
            addFocusedProtectedItem(items, savedFocused);
        }
        return items;
    }

    private void addFocusedProtectedItem(List<TvSearchBudget.ProtectedItem> out, String cardTag) {
        if (cardTag == null || !cardTag.startsWith("global-result:")) return;
        String rawKey = cardTag.substring("global-result:".length());
        if (rawKey.isEmpty()) return;
        if (tvResultAdapter != null) {
            int idx = tvResultAdapter.indexOfTag(cardTag);
            if (idx >= 0 && idx < tvResultAdapter.items.size()) {
                TvSearchMatcher.Hit hit = tvResultAdapter.items.get(idx);
                if (hit != null && hit.site != null && hit.video != null) {
                    out.add(new TvSearchBudget.ProtectedItem(hit.site.key, hit.video.id));
                    return;
                }
            }
        }
        TvSearchMatcher.HitId parsed = TvSearchMatcher.HitId.parseKey(rawKey);
        if (parsed != null) {
            SourceResult sr = results.get(parsed.siteKey);
            if (sr != null && sr.videos != null) {
                for (Cms.Video v : sr.videos) {
                    if (v != null && parsed.vodId.equals(v.id)) {
                        out.add(new TvSearchBudget.ProtectedItem(parsed.siteKey, parsed.vodId));
                        return;
                    }
                }
            }
            if (rawKey.indexOf('%') >= 0) {
                return;
            }
        }
        for (Map.Entry<String, SourceResult> entry : results.entrySet()) {
            String siteKey = entry.getKey();
            SourceResult sr = entry.getValue();
            if (siteKey == null
                    || siteKey.isEmpty()
                    || sr == null
                    || sr.videos == null
                    || rawKey.length() <= siteKey.length() + 1
                    || !rawKey.startsWith(siteKey)
                    || rawKey.charAt(siteKey.length()) != ':') {
                continue;
            }
            String candidateVodId = rawKey.substring(siteKey.length() + 1);
            for (Cms.Video v : sr.videos) {
                if (v != null && candidateVodId.equals(v.id)) {
                    out.add(new TvSearchBudget.ProtectedItem(siteKey, candidateVodId));
                    return;
                }
            }
        }
    }

    private String currentPaginationAnchorKey() {
        String focused = focusedTag(tvResultRecycler);
        if (focused != null && focused.startsWith("global-result:")) {
            return focused.substring("global-result:".length());
        }
        String saved = sourceFocus.get(activeFilter);
        if (saved != null && saved.startsWith("global-result:")) {
            return saved.substring("global-result:".length());
        }
        String last = "";
        for (String key : displayed) last = key;
        return last;
    }

    /**
     * Resolves the post-pagination focus target: prefers the first newly-revealed card at or after
     * {@code targetIndex} (e.g. card #25 after expanding from 24), else the first newly-added card
     * anywhere in {@code visible}, else retains {@code anchorKey} without ever jumping back to 0.
     */
    static int resolvePaginationFocusIndex(
            List<TvSearchMatcher.Hit> visible,
            Set<String> prevKeys,
            int targetIndex,
            String anchorKey) {
        if (visible == null || visible.isEmpty()) return -1;
        Set<String> before = prevKeys == null ? Collections.emptySet() : prevKeys;
        int start = Math.max(0, Math.min(targetIndex, visible.size()));
        for (int i = start; i < visible.size(); i++) {
            if (!before.contains(visible.get(i).stableKey())) {
                return i;
            }
        }
        for (int i = 0; i < start; i++) {
            if (!before.contains(visible.get(i).stableKey())) {
                return i;
            }
        }
        if (anchorKey != null && !anchorKey.isEmpty()) {
            for (int i = 0; i < visible.size(); i++) {
                if (anchorKey.equals(visible.get(i).stableKey())) {
                    return i;
                }
            }
        }
        return Math.max(0, Math.min(visible.size() - 1, start > 0 ? start - 1 : 0));
    }

    void triggerMoreResults() {
        if (!current()) return;
        int available = collectCurrentRankedHits().size();
        if (available <= shownLimit) loadNextPage();
        else {
            int prevShown = Math.min(available, shownLimit);
            pendingPaginationPrevKeys = new LinkedHashSet<>(displayed);
            pendingPaginationAnchorKey = currentPaginationAnchorKey();
            pendingPaginationTargetIndex = prevShown;
            pendingPaginationFocus = true;
            shownLimit = shownLimit > Integer.MAX_VALUE - 24 ? Integer.MAX_VALUE : shownLimit + 24;
            sourceLimits.put(activeFilter, shownLimit);
            renderResults();
        }
    }

    /**
     * Returns whether a late pagination completion may update the active view's visible limit,
     * scroll position, and focus target. Only allowed when the user is still on the exact same
     * filter tab and filter-selection epoch from which pagination was triggered; stale callbacks
     * from a prior source still update their source cache without hijacking "全部" or another tab.
     */
    static boolean shouldApplyPaginationViewUpdate(
            String requestedFilter,
            String currentFilter,
            int requestedFilterSerial,
            int currentFilterSerial) {
        String req = requestedFilter == null ? "" : requestedFilter;
        String cur = currentFilter == null ? "" : currentFilter;
        return req.equals(cur) && requestedFilterSerial == currentFilterSerial;
    }

    void loadNextPage() {
        if (!current() || pageRequests.get() != null) return;
        final SourceResult source = nextPageSource();
        if (source == null) return;
        final int prevVisibleCount = displayed.size();
        final Set<String> prevVisibleKeys = new LinkedHashSet<>(displayed);
        final String prevAnchorKey = currentPaginationAnchorKey();
        final String requestedFilter = activeFilter;
        final int requestedFilterSerial = filterSwitchSerial;
        final int serial = searchSerial;
        final TvSearchContext context = pageContext;
        final boolean lowRam = isLowRamTv();
        final boolean tvDevice = a.isTvDevice();
        final int stepCap = TvSearchBudget.pageStepCap(tvDevice, lowRam);
        final int globalCap = TvSearchBudget.globalCap(tvDevice, lowRam);
        final java.util.concurrent.atomic.AtomicReference<TvSearchPages> completed =
                new java.util.concurrent.atomic.AtomicReference<>();
        pageFailureSource = pageFailureReason = "";
        final SearchCoordinator[] owner = new SearchCoordinator[1];
        owner[0] =
                new SearchCoordinator(
                        (site, query) -> {
                            TvSearchPages next =
                                    source.pages.nextVideos(
                                            TvSearchMatcher.tvBoxSearchMatcher(
                                                    query, isExactSearchEnabled()),
                                            (term, page) ->
                                                    fetchSearchPage(context, site, term, page),
                                            stepCap,
                                            globalCap);
                            completed.set(next);
                            return next.videos;
                        },
                        (site, videos, outcome) ->
                                a.ui.post(
                                        () -> {
                                            TvSearchPages next = completed.getAndSet(null);
                                            if (!pageRequests.finish(owner[0])) return;
                                            if (!current()
                                                    || serial != searchSerial
                                                    || context == null
                                                    || !context.matches(
                                                            a.config, a.privateMode, a.engineEpoch)
                                                    || resultConfig != a.config
                                                    || resultPrivateMode != a.privateMode) return;
                                            if (results.get(site.key) != source) {
                                                renderResults();
                                                return;
                                            }
                                            if (next != null
                                                    && (outcome == SearchCoordinator.Outcome.RESULT
                                                            || outcome
                                                                    == SearchCoordinator.Outcome
                                                                            .EMPTY)) {
                                                SearchCoordinator.Outcome effectiveOutcome =
                                                        next.videos.isEmpty()
                                                                ? SearchCoordinator.Outcome.EMPTY
                                                                : SearchCoordinator.Outcome.RESULT;
                                                results.put(
                                                        site.key,
                                                        new SourceResult(
                                                                site,
                                                                next.videos,
                                                                effectiveOutcome,
                                                                next));
                                                boolean evicted =
                                                        TvSearchBudget
                                                                .enforceGlobalResultsCapByItems(
                                                                        results,
                                                                        activeFilter,
                                                                        site.key,
                                                                        protectedBudgetItems(),
                                                                        globalCap);
                                                SourceResult storedNext = results.get(site.key);
                                                if (evicted
                                                        || (storedNext != null
                                                                && storedNext.pages != null
                                                                && storedNext.pages.hasMore())) {
                                                    globalBudgetCapped = true;
                                                }
                                                if (evicted) pruneEvictedCards();
                                                int retainedNow = retainedVideoCount();
                                                if (retainedNow > peakRetainedVideos) {
                                                    peakRetainedVideos = retainedNow;
                                                }
                                                if (shouldApplyPaginationViewUpdate(
                                                        requestedFilter,
                                                        activeFilter,
                                                        requestedFilterSerial,
                                                        filterSwitchSerial)) {
                                                    shownLimit =
                                                            Math.min(
                                                                            Integer.MAX_VALUE - 24,
                                                                            shownLimit)
                                                                    + 24;
                                                    sourceLimits.put(activeFilter, shownLimit);
                                                    pendingPaginationPrevKeys = prevVisibleKeys;
                                                    pendingPaginationAnchorKey = prevAnchorKey;
                                                    pendingPaginationTargetIndex = prevVisibleCount;
                                                    pendingPaginationFocus = true;
                                                }
                                                recount();
                                                cacheResults();
                                            } else {
                                                pageFailureSource = site.key;
                                                pageFailureReason =
                                                        outcome == SearchCoordinator.Outcome.TIMEOUT
                                                                ? "下一页超时"
                                                                : outcome
                                                                                == SearchCoordinator
                                                                                        .Outcome
                                                                                        .VERIFICATION_REQUIRED
                                                                        ? "下一页需网站验证码"
                                                                        : outcome
                                                                                        == SearchCoordinator
                                                                                                .Outcome
                                                                                                .BUSY
                                                                                ? "下一页未完成"
                                                                                : "下一页请求失败";
                                            }
                                            updateStatus(sourceCount);
                                            scheduleRender();
                                        }),
                        Prefs.clampSearchTimeoutSeconds(a.prefs.getInt(Prefs.SEARCH_TIMEOUT, 20))
                                * 1000L,
                        40000L,
                        TvSearchPages.MAX_RESULTS);
        pageRequests.bind(owner[0]);
        owner[0].start(Collections.singletonList(source.site), submitted);
        renderResults();
    }

    void retrySelected() {
        SourceResult selected = results.get(activeFilter);
        if (!current() || selected == null || retryCoordinator != null) return;
        pageRequests.cancel();
        pageFailureSource = pageFailureReason = "";
        final TvSearchContext context = pageContext;
        final TvSearchBudget.BatchHandoff batches = new TvSearchBudget.BatchHandoff();
        if (activeRetryHandoff != null) activeRetryHandoff.close();
        activeRetryHandoff = batches;
        final String query = submitted;
        final int serial = searchSerial;
        final boolean lowRam = isLowRamTv();
        final boolean tvDevice = a.isTvDevice();
        final int stepCap = TvSearchBudget.pageStepCap(tvDevice, lowRam);
        final int globalCap = TvSearchBudget.globalCap(tvDevice, lowRam);
        if (retrySource != null) retrySource.setEnabled(false);
        if (emptyResult != null) emptyResult.setText("正在重新搜索此源…");
        final SearchCoordinator[] retryOwner = new SearchCoordinator[1];
        retryOwner[0] =
                new SearchCoordinator(
                        (site, ignored) -> firstPage(context, site, query, batches, stepCap),
                        (site, videos, outcome) ->
                                a.ui.post(
                                        () -> {
                                            boolean ownsRetry = retryCoordinator == retryOwner[0];
                                            if (ownsRetry) {
                                                retryCoordinator.close();
                                                retryCoordinator = null;
                                            }
                                            boolean valid =
                                                    ownsRetry
                                                            && current()
                                                            && serial == searchSerial
                                                            && context != null
                                                            && context.matches(
                                                                    a.config,
                                                                    a.privateMode,
                                                                    a.engineEpoch)
                                                            && resultConfig == a.config
                                                            && resultPrivateMode == a.privateMode
                                                            && a.isSiteEnabledInMultiSource(
                                                                    site.key);
                                            boolean accept =
                                                    valid
                                                            && (outcome
                                                                            == SearchCoordinator
                                                                                    .Outcome.RESULT
                                                                    || outcome
                                                                            == SearchCoordinator
                                                                                    .Outcome.EMPTY);
                                            TvSearchPages pages = batches.take(site.key, accept);
                                            batches.close();
                                            if (activeRetryHandoff == batches) {
                                                activeRetryHandoff = null;
                                            }
                                            if (!valid) return;
                                            List<Cms.Video> retained =
                                                    pages != null ? pages.videos : videos;
                                            learnSearchTitlesDeferred(retained);
                                            SearchCoordinator.Outcome effectiveOutcome =
                                                    outcome == SearchCoordinator.Outcome.RESULT
                                                                    && (retained == null
                                                                            || retained.isEmpty())
                                                            ? SearchCoordinator.Outcome.EMPTY
                                                            : outcome;
                                            results.put(
                                                    site.key,
                                                    new SourceResult(
                                                            site,
                                                            retained == null
                                                                    ? Collections.emptyList()
                                                                    : retained,
                                                            effectiveOutcome,
                                                            pages));
                                            boolean evicted =
                                                    TvSearchBudget.enforceGlobalResultsCapByItems(
                                                            results,
                                                            activeFilter,
                                                            site.key,
                                                            protectedBudgetItems(),
                                                            globalCap);
                                            SourceResult storedRetry = results.get(site.key);
                                            if (evicted
                                                    || (storedRetry != null
                                                            && storedRetry.pages != null
                                                            && storedRetry.pages.hasMore())) {
                                                globalBudgetCapped = true;
                                            }
                                            if (evicted) pruneEvictedCards();
                                            int retainedNow = retainedVideoCount();
                                            if (retainedNow > peakRetainedVideos) {
                                                peakRetainedVideos = retainedNow;
                                            }
                                            recount();
                                            cacheResults();
                                            updateStatus(sourceCount);
                                            scheduleRender();
                                        }),
                        Prefs.clampSearchTimeoutSeconds(a.prefs.getInt(Prefs.SEARCH_TIMEOUT, 20))
                                * 1000L,
                        40000L,
                        tvDevice ? TvSearchPages.MAX_RESULTS : 24);
        retryCoordinator = retryOwner[0];
        retryCoordinator.start(Collections.singletonList(selected.site), submitted);
    }

    private boolean allSourcesFailed() {
        if (sourceCount <= 0 || finished < sourceCount) return false;
        int healthy = 0;
        for (SourceResult r : results.values()) {
            if (r != null
                    && (r.outcome == SearchCoordinator.Outcome.RESULT
                            || r.outcome == SearchCoordinator.Outcome.EMPTY)) {
                healthy++;
            }
        }
        return healthy == 0 && !results.isEmpty();
    }

    void updateResultHeader() {
        if (tvHeaderTitle == null || tvHeaderMeta == null) return;
        boolean panMode =
                scopedSingleSite == null && activeSearchMode == PanSearchHub.MODE_PAN_SEARCH;
        if (submitted.isEmpty()) {
            String baseTitle = panMode ? "盘搜" : "探索与搜索";
            tvHeaderTitle.setText(a.privateMode ? (baseTitle + " · 隐私空间") : baseTitle);
            tvHeaderMeta.setText(panMode ? "盘搜模式" : "全源搜索");
            return;
        }
        tvHeaderTitle.setText("“" + submitted + "” 的结果");
        int count = collectCurrentRankedHits().size();
        String suffix =
                finished < sourceCount ? (count > 0 ? count + " 项 · 搜索中" : "搜索中…") : (count + " 项");
        tvHeaderMeta.setText((panMode ? "盘搜 · " : "全源搜索 · ") + suffix);
    }

    void updateStatus(int total) {
        updateResultHeader();
        String text =
                "搜索"
                        + " · "
                        + (finished == total ? "已完成" : "搜索中")
                        + " "
                        + finished
                        + "/"
                        + total
                        + " 来源 · "
                        + matched
                        + " 个命中";
        if (timedOut > 0) text += " · " + timedOut + " 超时";
        if (failed > 0) text += " · " + failed + " 失败";
        if (busy > 0) text += " · " + busy + " 未完成";
        int verification = 0;
        for (SourceResult result : results.values())
            if (result.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED) verification++;
        if (verification > 0) text += " · " + verification + " 需验证";
        if (status != null) {
            CharSequence prev = status.getText();
            if (prev == null || !text.equals(prev.toString())) {
                status.setText(text);
            }
        }
    }

    void cancelWork() {
        if (sourceDialog != null) sourceDialog.dismiss();
        pageRequests.cancel();
        pageFailureSource = pageFailureReason = "";
        if (activeBatchHandoff != null) {
            activeBatchHandoff.close();
            activeBatchHandoff = null;
        }
        if (activeRetryHandoff != null) {
            activeRetryHandoff.close();
            activeRetryHandoff = null;
        }
        if (retryCoordinator != null) {
            retryCoordinator.close();
            retryCoordinator = null;
        }
        if (coordinator != null) {
            coordinator.close();
            coordinator = null;
        }
        if (pendingRender != null) {
            a.ui.removeCallbacks(pendingRender);
            pendingRender = null;
        }
    }

    void clearCards() {
        for (LinearLayout card : posterCards.values()) {
            TvV17PosterCard.unbindCard(card);
            card.setOnClickListener(null);
            card.setOnKeyListener(null);
            card.setOnFocusChangeListener(null);
        }
        posterCards.clear();
        if (tvResultRecycler != null) {
            for (int i = 0; i < tvResultRecycler.getChildCount(); i++) {
                View child = tvResultRecycler.getChildAt(i);
                if (child instanceof ViewGroup && ((ViewGroup) child).getChildCount() > 0) {
                    View art = ((ViewGroup) child).getChildAt(0);
                    if (art instanceof TvSearchPosterArtView) {
                        ((TvSearchPosterArtView) art).clearPoster();
                    }
                }
                TvV17PosterCard.unbindCard(child);
            }
        }
        if (searchArtworkScope != 0) {
            ImageLoader.cancelScope(a, searchArtworkScope);
        }
        searchArtworkScope = ImageLoader.newScope();
    }

    void pruneEvictedCards() {
        if (posterCards.isEmpty()) return;
        Set<String> liveKeys = new HashSet<>();
        for (SourceResult r : results.values()) {
            if (r == null || r.videos == null) continue;
            for (int i = 0; i < r.videos.size(); i++) {
                Cms.Video v = r.videos.get(i);
                if (v != null && r.site != null) {
                    liveKeys.add(TvSearchMatcher.stableKey(r.site.key, v.id));
                }
            }
        }
        boolean displayedEvicted = false;
        Iterator<Map.Entry<String, LinearLayout>> it = posterCards.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, LinearLayout> entry = it.next();
            if (!liveKeys.contains(entry.getKey())) {
                LinearLayout card = entry.getValue();
                TvV17PosterCard.unbindCard(card);
                card.setOnClickListener(null);
                card.setOnKeyListener(null);
                card.setOnFocusChangeListener(null);
                it.remove();
                if (displayed.contains(entry.getKey())) displayedEvicted = true;
            }
        }
        if (displayedEvicted && resultGrid != null) {
            resetGrid();
        }
    }

    void scheduleRender() {
        scheduleRender(false);
    }

    private void scheduleRender(boolean immediate) {
        if (pendingRender != null) {
            if (!immediate) return;
            a.ui.removeCallbacks(pendingRender);
        }
        final int serial = searchSerial;
        pendingRender =
                () -> {
                    pendingRender = null;
                    if (!current() || serial != searchSerial) return;
                    if (sourceCount > 0) updateStatus(sourceCount);
                    renderFilters();
                    renderResults();
                };
        long coalesceMs =
                (a.isTvDevice() && (isLowRamTv() || searchSites.size() >= 24)) ? 180L : 90L;
        if (immediate) a.ui.post(pendingRender);
        else a.ui.postDelayed(pendingRender, coalesceMs);
    }

    private Button sourcePicker;
    private AppDialog sourceDialog;
    private String pinnedSource = "";

    /**
     * Pure-JVM visibility rule shared by normal search, fast resume, and snapshot/memory-reclaimed
     * restoration so the TV source filter strip ("全部 / 选源 / 当前来源") never vanishes after
     * returning from playback or detail screens.
     */
    static boolean shouldShowTvFilterBar(
            boolean tvDevice, String submittedQuery, int totalSources, int storedResultCount) {
        if (!tvDevice) return false;
        if (TvSearchMatcher.isBlankQuery(submittedQuery)) return false;
        return totalSources > 0 || storedResultCount > 0;
    }

    private void syncFilterBarVisibility() {
        syncFilterBarVisibility(
                shouldShowTvFilterBar(a.isTvDevice(), submitted, sourceCount, results.size()));
    }

    private void syncFilterBarVisibility(boolean show) {
        if (filterScrollView == null) return;
        int targetVis = show ? View.VISIBLE : View.GONE;
        if (filterScrollView.getVisibility() != targetVis) {
            filterScrollView.setVisibility(targetVis);
        }
        int targetFocusability =
                show ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS;
        if (filterScrollView.getDescendantFocusability() != targetFocusability) {
            filterScrollView.setDescendantFocusability(targetFocusability);
        }
    }

    void renderFilters() {
        if (sourceFilters == null) return;
        boolean tv = a.isTvDevice();
        if (tv && !shouldShowTvFilterBar(true, submitted, sourceCount, results.size())) {
            syncFilterBarVisibility(false);
            return;
        }
        if (!filterButtons.containsKey("")) {
            addFilter("全部", "");
            pinnedSource = "";
            if (tv) {
                sourcePicker =
                        makeTvActionPill("选源", "search-filter-more", true, this::showSources);
                sourcePicker.setTextSize(12);
                sourcePicker.setMinimumWidth(a.dp(72));
                sourcePicker.setMinWidth(a.dp(72));
                sourcePicker.setPadding(a.dp(10), 0, a.dp(10), 0);
                sourcePicker.setVisibility(View.GONE);
                sourcePicker.setOnKeyListener(
                        (v, code, event) -> {
                            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                                focusSelectedResults();
                                return true;
                            }
                            if (code == KeyEvent.KEYCODE_DPAD_UP && groupScopeBtn != null) {
                                return groupScopeBtn.requestFocus();
                            }
                            return false;
                        });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(32));
                lp.setMargins(a.dp(2), 0, a.dp(7), 0);
                sourceFilters.addView(sourcePicker, lp);
            }
        }
        int count = 0;
        for (SourceResult result : results.values()) {
            if (result.videos == null || result.videos.isEmpty()) continue;
            count++;
            if (tv && filterButtons.size() >= 3) continue;
            if (!filterButtons.containsKey(result.site.key)) {
                addFilter(sourceLabel(result.site), result.site.key);
            }
        }
        if (tv) {
            if (sourcePicker != null) {
                if (count == 0) sourcePicker.setVisibility(View.GONE);
                if (count > 0) {
                    String label = "选源 " + count;
                    if (!label.contentEquals(sourcePicker.getText())) {
                        sourcePicker.setText(label);
                        sourcePicker.setContentDescription("选择来源，共 " + count + " 个");
                    }
                    TvUiIcon.attach(a, sourcePicker, null, TvUiIcon.Kind.CHEVRON_DOWN, 10, 4);
                    sourcePicker.setVisibility(View.VISIBLE);
                }
            }
            // Pin a selected source outside the shortcuts, without growing the strip over time.
            if (!pinnedSource.isEmpty() && !pinnedSource.equals(activeFilter)) {
                Button oldPinned = filterButtons.remove(pinnedSource);
                if (oldPinned != null) sourceFilters.removeView(oldPinned);
                filterBgs.remove(pinnedSource);
                filterSprings.remove(pinnedSource);
                filterNames.remove(pinnedSource);
                renderedFilterLabels.remove(pinnedSource);
                renderedFilterStates.remove(pinnedSource);
                pinnedSource = "";
            }
        }
        if (!activeFilter.isEmpty() && !filterButtons.containsKey(activeFilter)) {
            Cms.Site matchedSite = null;
            for (Cms.Site site : searchSites) {
                if (activeFilter.equals(site.key)) {
                    matchedSite = site;
                    break;
                }
            }
            if (matchedSite == null) {
                SourceResult stored = results.get(activeFilter);
                if (stored != null) matchedSite = stored.site;
            }
            if (matchedSite != null) {
                addFilter(sourceLabel(matchedSite), matchedSite.key);
                pinnedSource = matchedSite.key;
                if (tv) {
                    Button pinned = filterButtons.get(activeFilter);
                    if (pinned != null) {
                        sourceFilters.removeView(pinned);
                        sourceFilters.addView(pinned, Math.min(2, sourceFilters.getChildCount()));
                    }
                }
            }
        }
        updateFilterLabels();
        if (tv) {
            syncFilterBarVisibility(true);
        }
    }

    private void showSources() {
        if (!current() || sourceDialog != null) return;
        // New hits only enter the next snapshot. Never reorder the tile under the remote.
        List<SourceResult> choices = new ArrayList<>();
        int selected = 0;
        for (SourceResult r : results.values()) {
            if (r.videos == null || r.videos.isEmpty()) continue;
            if (activeFilter.equals(r.site.key)) selected = choices.size();
            choices.add(r);
        }
        if (!choices.isEmpty()) new SourcePickerPanel(choices).show(selected);
    }

    private final class SourcePickerPanel {
        final List<SourceResult> choices;
        final int serial = searchSerial;
        final LinearLayout body = a.vertical();
        final TextView fullName = a.text("", 14, TEXT_PRIMARY);
        final TextView page = a.text("", 12, TEXT_SECONDARY);
        final TextView[] cells = new TextView[TvSearchSourceGrid.PAGE];
        final int cols = TvSearchSourceGrid.COLUMNS;
        int start;

        SourcePickerPanel(List<SourceResult> choices) {
            this.choices = choices;
        }

        void show(int selected) {
            LinearLayout header = a.row();
            header.setGravity(Gravity.CENTER_VERTICAL);
            fullName.setSingleLine(true);
            fullName.setEllipsize(TextUtils.TruncateAt.END);
            header.addView(fullName, new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(page);
            body.addView(header, new LinearLayout.LayoutParams(-1, a.dp(34)));
            for (int row = 0; row < cells.length && row < choices.size(); row += cols) {
                LinearLayout line = a.row();
                for (int col = 0; col < cols; col++) {
                    final int slot = row + col;
                    TextView cell = a.text("", 13, TEXT_PRIMARY);
                    cells[slot] = cell;
                    cell.setTag("search-source-slot:" + slot);
                    cell.setGravity(Gravity.CENTER);
                    cell.setSingleLine(true);
                    cell.setEllipsize(TextUtils.TruncateAt.END);
                    cell.setPadding(a.dp(8), 0, a.dp(8), 0);
                    cell.setFocusable(true);
                    cell.setFocusableInTouchMode(true);
                    UiCompat.setDefaultFocusHighlightEnabled(cell, false);
                    cell.setOnFocusChangeListener((v, focused) -> style(slot));
                    cell.setOnClickListener(v -> choose(slot));
                    cell.setOnKeyListener((v, key, event) -> navigate(slot, key, event));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, a.dp(42), 1);
                    lp.setMargins(a.dp(3), a.dp(3), a.dp(3), a.dp(3));
                    line.addView(cell, lp);
                }
                body.addView(line, new LinearLayout.LayoutParams(-1, -2));
            }
            if (choices.size() > cells.length) {
                TextView hint = a.text("左右移到边缘继续按可翻页，返回关闭", 12, TEXT_SECONDARY);
                hint.setGravity(Gravity.CENTER);
                body.addView(hint, new LinearLayout.LayoutParams(-1, a.dp(30)));
            }
            bind(selected);
            sourceDialog =
                    new AppDialog.Builder(a)
                            .setWide(true)
                            .setTitle("选择来源  ·  " + choices.size())
                            .setView(body)
                            .create();
            sourceDialog.setOnDismissListener(
                    d -> {
                        if (sourceDialog == d) sourceDialog = null;
                    });
            sourceDialog.show();
            cells[selected % cells.length].requestFocus();
        }

        void bind(int index) {
            start = index / cells.length * cells.length;
            page.setText(
                    (start / cells.length + 1) + " / " + TvSearchSourceGrid.pages(choices.size()));
            for (int i = 0; i < cells.length && cells[i] != null; i++) {
                TextView cell = cells[i];
                if (start + i >= choices.size()) {
                    cell.setVisibility(View.INVISIBLE);
                    continue;
                }
                cell.setVisibility(View.VISIBLE);
                SourceResult result = choices.get(start + i);
                cell.setSelected(activeFilter.equals(result.site.key));
                cell.setText(sourceLabel(result.site));
                TvUiIcon.attach(a, cell, cell.isSelected() ? TvUiIcon.Kind.CHECK : null, 11, 5);
                style(i);
            }
        }

        void style(int slot) {
            if (start + slot >= choices.size()) return;
            TextView cell = cells[slot];
            boolean focus = cell.hasFocus();
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(a.dp(10));
            bg.setColor(focus ? TvV17Theme.FOCUS : cell.isSelected() ? 0xff284d59 : 0x18ffffff);
            cell.setBackground(bg);
            cell.setTextColor(
                    focus ? TEXT_ON_LIGHT : cell.isSelected() ? 0xff9debe1 : TEXT_PRIMARY);
            if (focus) {
                SourceResult result = choices.get(start + slot);
                fullName.setText(sourceLabel(result.site) + "  ·  " + result.videos.size() + " 项");
            }
        }

        boolean navigate(int slot, int key, KeyEvent event) {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            int index = start + slot;
            int count = choices.size();
            int next;
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    next = TvSearchSourceGrid.move(index, count, -1);
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    next = TvSearchSourceGrid.move(index, count, 1);
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    next = TvSearchSourceGrid.move(index, count, -cols);
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    next = TvSearchSourceGrid.move(index, count, cols);
                    break;
                case KeyEvent.KEYCODE_PAGE_UP:
                    next = TvSearchSourceGrid.turn(index, count, -1);
                    break;
                case KeyEvent.KEYCODE_PAGE_DOWN:
                    next = TvSearchSourceGrid.turn(index, count, 1);
                    break;
                default:
                    return false;
            }
            if (next / cells.length != start / cells.length) bind(next);
            cells[next % cells.length].requestFocus();
            return true;
        }

        void choose(int slot) {
            if (sourceDialog == null || start + slot >= choices.size()) return;
            String key = choices.get(start + slot).site.key;
            sourceDialog.dismiss();
            if (!current() || serial != searchSerial || !results.containsKey(key)) return;
            userMovedRightPaneFocus = true;
            selectFilter(key);
        }
    }

    void addFilter(String label, final String key) {
        final Button b;
        if (a.isTvDevice()) {
            b = new Button(a);
            b.setText(label);
            b.setTag("search-filter:" + key);
            b.setAllCaps(false);
            b.setIncludeFontPadding(false);
            b.setStateListAnimator(null);
            b.setOutlineProvider(null);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                b.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
                b.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
            }
            final GradientDrawable pillBg = new GradientDrawable();
            pillBg.setCornerRadius(a.dp(16));
            pillBg.setColor(BG_FILTER);
            b.setBackground(pillBg);
            filterBgs.put(key, pillBg);
            final int idleStrokePx = Math.max(1, a.dp(1));
            final FocusMotion.SpringHandle filterSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            b,
                            1.04f,
                            p -> {
                                boolean selected = key.equals(activeFilter);
                                int baseFill = selected ? BG_FILTER_SELECTED : BG_FILTER;
                                int baseStroke =
                                        selected ? BORDER_FILTER_SELECTED : Color.TRANSPARENT;
                                int baseText = selected ? TEXT_PRIMARY : TEXT_SECONDARY;
                                pillBg.setColor(
                                        FocusMotion.lerpColor(baseFill, TvV17Theme.FOCUS, p));
                                pillBg.setStroke(
                                        selected ? idleStrokePx : 0,
                                        FocusMotion.lerpColor(baseStroke, Color.TRANSPARENT, p));
                                b.setTextColor(FocusMotion.lerpColor(baseText, TEXT_ON_LIGHT, p));
                            });
            filterSprings.put(key, filterSpring);
            UiCompat.setDefaultFocusHighlightEnabled(b, false);
            b.setFocusable(true);
            b.setFocusableInTouchMode(true);
            // Confirm selects filter if unselected, or enters poster wall if already active!
            b.setOnClickListener(
                    v -> {
                        if (!current()) return;
                        if (!key.equals(activeFilter)) {
                            selectFilter(key);
                        } else {
                            focusSelectedResults();
                        }
                    });
        } else {
            b = a.button(label, "search-filter:" + key, () -> selectFilter(key));
        }
        b.setTextSize(12);
        b.setMinWidth(a.dp(58));
        b.setMinimumWidth(a.dp(58));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(a.dp(14), 0, a.dp(14), 0);
        b.setSingleLine(true);
        b.setEllipsize(null);
        b.setGravity(Gravity.CENTER);
        b.setContentDescription(label);
        b.setOnFocusChangeListener(
                (v, focus) -> {
                    if (focus && !suppressFilterFocusTrack) {
                        userMovedRightPaneFocus = true;
                    }
                    if (focus && a.isTvDevice()) {
                        scrollFilterPillIntoView(b);
                    }
                    styleFilter(b, key, focus);
                });
        if (a.isTvDevice()) {
            b.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            userMovedRightPaneFocus = true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            if (groupScopeBtn != null
                                    && groupScopeBtn.getVisibility() == View.VISIBLE) {
                                groupScopeBtn.requestFocus();
                                return true;
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (suggestionScroll != null
                                    && suggestionScroll.getVisibility() == View.VISIBLE
                                    && titleSuggestions != null) {
                                View firstSug = findFirstFocusable(titleSuggestions);
                                if (firstSug != null) {
                                    firstSug.requestFocus();
                                    return true;
                                }
                            }
                            focusSelectedResults();
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                && (key.isEmpty()
                                        || (sourceFilters != null
                                                && sourceFilters.indexOfChild(v) == 0))) {
                            return restoreLeftFocus();
                        }
                        return false;
                    });
        }
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, a.dp(32));
        size.setMargins(a.dp(2), 0, a.dp(7), 0);
        if (a.isTvDevice()) {
            b.setMaxWidth(a.dp(150));
            b.setEllipsize(TextUtils.TruncateAt.END);
        }
        sourceFilters.addView(b, size);
        filterButtons.put(key, b);
        filterNames.put(key, label);
        styleFilter(b, key, false);
    }

    void rememberSourcePosition() {
        sourceLimits.put(activeFilter, shownLimit);
        if (tvResultRecycler != null && tvResultLayout != null) {
            int firstPos = tvResultLayout.findFirstVisibleItemPosition();
            if (firstPos >= 0) {
                View child = tvResultLayout.findViewByPosition(firstPos);
                int topOff = child == null ? 0 : child.getTop() - tvResultRecycler.getPaddingTop();
                sourceScrollPos.put(activeFilter, firstPos);
                sourceScrollOffset.put(activeFilter, topOff);
                savedRecyclerPos = firstPos;
                savedRecyclerOffset = topOff;
            }
            String tag = focusedTag(tvResultRecycler);
            if (tag != null) sourceFocus.put(activeFilter, tag);
            return;
        }
        if (resultScroll == null) return;
        sourceScroll.put(activeFilter, resultScroll.getScrollY());
        String tag = focusedTag(resultGrid);
        if (tag != null) sourceFocus.put(activeFilter, tag);
    }

    void selectFilter(final String key) {
        if (!current()) return;
        if (key.equals(activeFilter)) return;
        rememberSourcePosition();
        focusNewResults = false;
        pendingPaginationFocus = false;
        deferredRerankPending = false;
        displayed.clear();
        displayedItems.clear();
        filterSwitchSerial++;
        activeFilter = key;
        shownLimit = sourceLimits.containsKey(key) ? sourceLimits.get(key) : 24;
        renderFilters();
        updateResultHeader();
        if (a.isTvDevice()) {
            renderResults();
        } else {
            resetGrid();
            renderResults();
        }
        if (!key.isEmpty()) {
            SourceResult selected = results.get(key);
            if (selected != null
                    && selected.videos.isEmpty()
                    && selected.pages != null
                    && selected.pages.hasMore()) {
                loadNextPage();
            }
        }
        if (tvResultRecycler != null && tvResultLayout != null) {
            final int pos = sourceScrollPos.containsKey(key) ? sourceScrollPos.get(key) : 0;
            final int off = sourceScrollOffset.containsKey(key) ? sourceScrollOffset.get(key) : 0;
            final int serial = searchSerial;
            tvResultRecycler.post(
                    () -> {
                        if (current()
                                && serial == searchSerial
                                && key.equals(activeFilter)
                                && tvResultAdapter != null
                                && pos < tvResultAdapter.getItemCount()) {
                            tvResultLayout.scrollToPositionWithOffset(pos, off);
                        }
                    });
        } else if (resultScroll != null) {
            final int scroll = sourceScroll.containsKey(key) ? sourceScroll.get(key) : 0;
            final int serial = searchSerial;
            resultScroll.post(
                    () -> {
                        if (current() && serial == searchSerial && key.equals(activeFilter))
                            resultScroll.scrollTo(0, scroll);
                    });
        }
    }

    void focusSelectedResults() {
        focusSelectedResultsInternal();
    }

    private boolean focusSelectedResultsInternal() {
        if (!current()) return false;
        String tag = sourceFocus.get(activeFilter);
        if (tvResultRecycler != null && tvResultRecycler.getVisibility() == View.VISIBLE) {
            if (tag != null && !tag.isEmpty()) {
                View target = tvResultRecycler.findViewWithTag(tag);
                if (target != null && target.isShown() && target.requestFocus()) return true;
                int idx = tvResultAdapter == null ? -1 : tvResultAdapter.indexOfTag(tag);
                if (idx >= 0) {
                    focusCardAt(idx);
                    return true;
                }
            }
            if (tvResultAdapter != null && tvResultAdapter.getItemCount() > 0) {
                focusCardAt(0);
                return true;
            }
        } else {
            View target = tag == null ? null : a.root.findViewWithTag(tag);
            if (target == null && !displayed.isEmpty())
                target = posterCards.get(displayed.iterator().next());
            if (target != null && target.isShown() && target.requestFocus()) return true;
        }
        if (retryAllBtn != null && retryAllBtn.isShown() && retryAllBtn.requestFocus()) return true;
        if (retrySource != null && retrySource.isShown() && retrySource.requestFocus()) return true;
        return moreResults != null && moreResults.isShown() && moreResults.requestFocus();
    }

    private void focusRestoredCard(final int position, final int restorePos, final int restoreOff) {
        if (tvResultRecycler == null
                || tvResultLayout == null
                || tvResultAdapter == null
                || position < 0
                || position >= tvResultAdapter.getItemCount()) return;
        int targetScrollPos =
                (restorePos >= 0 && restorePos < tvResultAdapter.getItemCount())
                        ? restorePos
                        : position;
        int targetScrollOff =
                (restorePos >= 0 && restorePos < tvResultAdapter.getItemCount())
                        ? restoreOff
                        : a.dp(8);
        tvResultLayout.scrollToPositionWithOffset(targetScrollPos, targetScrollOff);
        RecyclerView.ViewHolder immediate =
                tvResultRecycler.findViewHolderForAdapterPosition(position);
        if (immediate != null && immediate.itemView.isShown()) {
            pendingRestoredResultFocus = false;
            immediate.itemView.requestFocus();
            return;
        }
        pendingRestoredResultFocus = true;
        final int serial = searchSerial;
        tvResultRecycler.post(
                () -> {
                    if (!current() || serial != searchSerial || tvResultRecycler == null) {
                        pendingRestoredResultFocus = false;
                        return;
                    }
                    RecyclerView.ViewHolder bound =
                            tvResultRecycler.findViewHolderForAdapterPosition(position);
                    if (bound != null && bound.itemView.isShown()) {
                        pendingRestoredResultFocus = false;
                        bound.itemView.requestFocus();
                        return;
                    }
                    tvResultLayout.scrollToPositionWithOffset(position, a.dp(8));
                    tvResultRecycler.post(
                            () -> {
                                pendingRestoredResultFocus = false;
                                if (!current()
                                        || serial != searchSerial
                                        || tvResultRecycler == null) return;
                                RecyclerView.ViewHolder retryBound =
                                        tvResultRecycler.findViewHolderForAdapterPosition(position);
                                if (retryBound != null) retryBound.itemView.requestFocus();
                            });
                });
    }

    private void focusCardAt(final int position) {
        if (tvResultRecycler == null
                || tvResultLayout == null
                || tvResultAdapter == null
                || position < 0
                || position >= tvResultAdapter.getItemCount()) return;
        RecyclerView.ViewHolder vh = tvResultRecycler.findViewHolderForAdapterPosition(position);
        if (vh != null && vh.itemView.isShown()) {
            vh.itemView.requestFocus();
            return;
        }
        tvResultLayout.scrollToPositionWithOffset(position, a.dp(8));
        final int serial = searchSerial;
        tvResultRecycler.post(
                () -> {
                    if (!current() || serial != searchSerial || tvResultRecycler == null) return;
                    RecyclerView.ViewHolder bound =
                            tvResultRecycler.findViewHolderForAdapterPosition(position);
                    if (bound != null) {
                        bound.itemView.requestFocus();
                    } else {
                        tvResultRecycler.post(
                                () -> {
                                    if (!current()
                                            || serial != searchSerial
                                            || tvResultRecycler == null) return;
                                    RecyclerView.ViewHolder retryBound =
                                            tvResultRecycler.findViewHolderForAdapterPosition(
                                                    position);
                                    if (retryBound != null) retryBound.itemView.requestFocus();
                                });
                    }
                });
    }

    void styleFilter(Button b, String key, boolean focused) {
        boolean selected = key.equals(activeFilter);
        int stateBits = (selected ? 1 : 0) | (focused ? 2 : 0);
        Integer prevState = renderedFilterStates.get(key);
        if (prevState != null && prevState.intValue() == stateBits) return;
        renderedFilterStates.put(key, Integer.valueOf(stateBits));
        b.setSelected(selected);
        b.setTypeface(null, (selected || focused) ? Typeface.BOLD : Typeface.NORMAL);
        if (a.isTvDevice()) {
            FocusMotion.SpringHandle sh = filterSprings.get(key);
            if (sh != null) {
                if (sh.focused != focused) sh.setFocused(focused);
                else sh.refresh();
                return;
            }
            GradientDrawable bg = filterBgs.get(key);
            if (bg != null) {
                if (focused) {
                    bg.setColor(TvV17Theme.FOCUS);
                    bg.setStroke(0, Color.TRANSPARENT);
                } else if (selected) {
                    bg.setColor(BG_FILTER_SELECTED);
                    bg.setStroke(Math.max(1, a.dp(1.2f)), BORDER_FILTER_SELECTED);
                } else {
                    bg.setColor(BG_FILTER);
                    bg.setStroke(0, Color.TRANSPARENT);
                }
            }
            if (focused) {
                b.setTextColor(TEXT_ON_LIGHT);
            } else if (selected) {
                b.setTextColor(TEXT_PRIMARY);
            } else {
                b.setTextColor(TEXT_SECONDARY);
            }
        } else {
            FocusMotion.style(
                    a,
                    b,
                    focused,
                    selected ? 0xff465c76 : 0xff272f3a,
                    MainActivity.WHITE,
                    17,
                    selected ? MainActivity.WHITE : 0xffc2cbd7,
                    MainActivity.DARK,
                    true,
                    1.035f);
        }
    }

    boolean hasVerification() {
        for (SourceResult result : results.values())
            if (result.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED) return true;
        return false;
    }

    private List<TvSearchMatcher.Hit> collectRankedHitsForFilter(String filterKey) {
        if (submitted.isEmpty() || results.isEmpty()) return Collections.emptyList();
        boolean allFilter = filterKey == null || filterKey.isEmpty();
        String expectedKey = searchSerial + "|" + searchSourceArrivals + "|" + results.size();
        if (allFilter && expectedKey.equals(lastAllCountKey) && lastAllRankedHits != null) {
            return lastAllRankedHits;
        }
        List<TvSearchMatcher.Hit> hits = TvSearchMatcher.sourceHits(results.values(), filterKey);
        if (allFilter) {
            hits = TvSearchMatcher.rankHitsForAllTab(submitted, hits, isExactSearchEnabled());
            lastAllCountKey = expectedKey;
            lastAllCountValue = hits.size();
            lastAllRankedHits = hits;
        }
        return hits;
    }

    private List<TvSearchMatcher.Hit> collectCurrentRankedHits() {
        return collectRankedHitsForFilter(activeFilter);
    }

    void updateFilterLabels() {
        int totalVideos = -1;
        String expectedCountKey = searchSerial + "|" + searchSourceArrivals + "|" + results.size();
        for (Map.Entry<String, Button> entry : filterButtons.entrySet()) {
            Button b = entry.getValue();
            String key = entry.getKey();
            if (a.isTvDevice()) {
                String suffix;
                if (key.isEmpty()) {
                    if (totalVideos < 0) {
                        if (expectedCountKey.equals(lastAllCountKey)) {
                            totalVideos = lastAllCountValue;
                        } else {
                            totalVideos = collectRankedHitsForFilter("").size();
                        }
                    }
                    suffix =
                            finished < sourceCount
                                    ? (totalVideos > 0 ? " " + totalVideos : " · 搜索中")
                                    : totalVideos == 0
                                                    && (failed > 0
                                                            || timedOut > 0
                                                            || busy > 0
                                                            || hasVerification())
                                            ? " 0"
                                            : " " + totalVideos;
                } else {
                    SourceResult result = results.get(key);
                    boolean hasMore =
                            result != null && result.pages != null && result.pages.hasMore();
                    int siteCount = result == null ? 0 : result.videos.size();
                    suffix =
                            result == null
                                    ? " · 搜索中"
                                    : result.outcome == SearchCoordinator.Outcome.RESULT
                                                    || result.outcome
                                                            == SearchCoordinator.Outcome.EMPTY
                                            ? (hasMore
                                                    ? (siteCount == 0
                                                            ? " · 待加载"
                                                            : " " + siteCount + "+")
                                                    : " " + siteCount)
                                            : result.outcome == SearchCoordinator.Outcome.TIMEOUT
                                                    ? " · 超时"
                                                    : result.outcome
                                                                    == SearchCoordinator.Outcome
                                                                            .VERIFICATION_REQUIRED
                                                            ? " · 验证"
                                                            : result.outcome
                                                                            == SearchCoordinator
                                                                                    .Outcome.BUSY
                                                                    ? " · 未完成"
                                                                    : " · 失败";
                }
                String fullText = filterNames.get(key) + suffix;
                if (!fullText.equals(renderedFilterLabels.get(key))) {
                    renderedFilterLabels.put(key, fullText);
                    b.setText(fullText);
                }
            }
            styleFilter(b, key, b.hasFocus());
        }
    }

    void resetGrid() {
        if (a.isTvDevice()) return;
        resultBody.removeAllViews();
        displayed.clear();
        displayedItems.clear();
        lastRow = null;
        resultGrid = a.vertical();
        resultGrid.setClipChildren(false);
        resultBody.addView(resultGrid);
        emptyResult = a.text("等待匹配结果…", 15, MainActivity.MUTED);
        emptyResult.setPadding(a.dp(8), a.dp(24), 0, 0);
        resultBody.addView(emptyResult);
        retrySource = a.navButton("重新搜索此源", "search-retry-source", this::retrySelected);
        retrySource.setVisibility(View.GONE);
        a.addButton(resultBody, retrySource);
        moreResults = a.navButton("显示更多结果", "search-more-results", this::triggerMoreResults);
        moreResults.setVisibility(View.GONE);
        a.addButton(resultBody, moreResults);
        resultHint = a.text("已显示当前取得的结果。", 12, MainActivity.MUTED);
        resultHint.setVisibility(View.GONE);
        resultBody.addView(resultHint);
    }

    void renderResults() {
        if (a.isTvDevice()) {
            renderTvResults();
            return;
        }
        renderLegacyResults();
    }

    /**
     * Projects the visible poster-wall slice from canonical {@code ranked} hits while protecting
     * the currently focused card from eviction or index shift during passive background arrivals
     * (such as a late single-source pagination callback after the user switched to "全部").
     *
     * <p>New higher-priority items remain in the source cache and {@code ranked}; they immediately
     * take rank #1 on explicit filter switches, pagination expansion on the active view, leaving
     * the poster wall, or active re-search.
     */
    static List<TvSearchMatcher.Hit> projectVisibleHits(
            List<TvSearchMatcher.Hit> ranked,
            int shownLimit,
            List<String> previousDisplayedKeys,
            String focusedKey,
            boolean preserveFocusedPosition) {
        if (ranked == null || ranked.isEmpty() || shownLimit <= 0) {
            return Collections.emptyList();
        }
        int showCount = Math.min(ranked.size(), shownLimit);
        List<TvSearchMatcher.Hit> canonical = new ArrayList<>(ranked.subList(0, showCount));
        if (!preserveFocusedPosition
                || focusedKey == null
                || focusedKey.isEmpty()
                || previousDisplayedKeys == null
                || previousDisplayedKeys.isEmpty()) {
            return canonical;
        }
        int oldFocusIdx = previousDisplayedKeys.indexOf(focusedKey);
        if (oldFocusIdx < 0 || oldFocusIdx >= showCount) {
            return canonical;
        }
        Map<String, TvSearchMatcher.Hit> byKey = new LinkedHashMap<>(ranked.size() * 2);
        for (TvSearchMatcher.Hit hit : ranked) {
            byKey.put(hit.stableKey(), hit);
        }
        if (!byKey.containsKey(focusedKey)) {
            return canonical;
        }
        int newFocusIdx = -1;
        for (int i = 0; i < canonical.size(); i++) {
            if (focusedKey.equals(canonical.get(i).stableKey())) {
                newFocusIdx = i;
                break;
            }
        }
        boolean prefixUnchanged = newFocusIdx == oldFocusIdx;
        if (prefixUnchanged) {
            for (int i = 0; i <= oldFocusIdx; i++) {
                if (!previousDisplayedKeys.get(i).equals(canonical.get(i).stableKey())) {
                    prefixUnchanged = false;
                    break;
                }
            }
        }
        if (prefixUnchanged) {
            return canonical;
        }
        List<TvSearchMatcher.Hit> stabilized = new ArrayList<>(showCount);
        Set<String> included = new LinkedHashSet<>(showCount * 2);
        for (String prevKey : previousDisplayedKeys) {
            if (stabilized.size() >= showCount) break;
            TvSearchMatcher.Hit hit = byKey.get(prevKey);
            if (hit != null && included.add(prevKey)) {
                stabilized.add(hit);
            }
        }
        for (TvSearchMatcher.Hit hit : ranked) {
            if (stabilized.size() >= showCount) break;
            if (included.add(hit.stableKey())) {
                stabilized.add(hit);
            }
        }
        return stabilized;
    }

    private static boolean sameHitOrder(
            List<TvSearchMatcher.Hit> a, List<TvSearchMatcher.Hit> b, int count) {
        if (a == null || b == null || a.size() < count || b.size() < count) return false;
        for (int i = 0; i < count; i++) {
            if (!a.get(i).stableKey().equals(b.get(i).stableKey())) return false;
        }
        return true;
    }

    private void renderTvResults() {
        if (tvResultRecycler == null || tvResultAdapter == null) return;
        long renderStart = android.os.SystemClock.elapsedRealtime();
        if (submitted.isEmpty()) {
            deferredRerankPending = false;
            if (tvResultRecycler != null) tvResultRecycler.setVisibility(View.GONE);
            if (tvStateContainer != null) tvStateContainer.setVisibility(View.GONE);
            if (tvFooterRow != null) tvFooterRow.setVisibility(View.GONE);
            syncFilterBarVisibility(false);
            updateResultHeader();
            return;
        }
        showingTvLiveSuggestions = false;
        if (tvRecentScroll != null) tvRecentScroll.setVisibility(View.GONE);
        if (tvRecentContainer != null) tvRecentContainer.setVisibility(View.GONE);
        if (filterButtons.isEmpty()
                && shouldShowTvFilterBar(true, submitted, sourceCount, results.size())) {
            renderFilters();
        } else {
            syncFilterBarVisibility();
        }
        renderPasses++;

        // Preserve focus strictly on the same siteKey:vodId without letting slow arrivals evict or
        // shift it!
        String currentWallFocusTag = focusedTag(tvResultRecycler);
        boolean hadWallFocus = currentWallFocusTag != null;
        String currentWallFocusKey =
                hadWallFocus && currentWallFocusTag.startsWith("global-result:")
                        ? currentWallFocusTag.substring("global-result:".length())
                        : "";
        boolean preserveFocusedPosition =
                hadWallFocus && !restoringResults && !pendingPaginationFocus && !focusNewResults;

        List<TvSearchMatcher.Hit> ranked = collectCurrentRankedHits();
        int available = ranked.size();
        int showCount = Math.min(available, shownLimit);
        List<TvSearchMatcher.Hit> visible =
                projectVisibleHits(
                        ranked,
                        shownLimit,
                        new ArrayList<>(displayed),
                        currentWallFocusKey,
                        preserveFocusedPosition);
        deferredRerankPending =
                preserveFocusedPosition
                        && showCount > 0
                        && !sameHitOrder(visible, ranked, showCount);

        displayed.clear();
        displayedItems.clear();
        for (int i = 0; i < visible.size(); i++) {
            TvSearchMatcher.Hit hit = visible.get(i);
            displayed.add(hit.stableKey());
            if (hit.site != null && hit.video != null) {
                displayedItems.add(new TvSearchBudget.ProtectedItem(hit.site.key, hit.video.id));
            }
        }

        tvResultAdapter.submitList(visible);

        if (visible.isEmpty()) {
            tvResultRecycler.setVisibility(View.GONE);
            tvStateContainer.setVisibility(View.VISIBLE);
            bindEmptyOrErrorState();
        } else {
            tvStateContainer.setVisibility(View.GONE);
            tvResultRecycler.setVisibility(View.VISIBLE);
            if (restoringResults) {
                restoringResults = false;
                String targetTag = resolveResumeFocusTag();
                if (savedRecyclerPos >= 0 && savedRecyclerPos < visible.size()) {
                    tvResultLayout.scrollToPositionWithOffset(
                            savedRecyclerPos, savedRecyclerOffset);
                }
                if (targetTag != null && !targetTag.isEmpty()) {
                    int idx = tvResultAdapter.indexOfTag(targetTag);
                    if (idx >= 0) {
                        focusRestoredCard(idx, savedRecyclerPos, savedRecyclerOffset);
                    }
                }
            } else if (pendingPaginationFocus) {
                pendingPaginationFocus = false;
                int targetIdx =
                        resolvePaginationFocusIndex(
                                visible,
                                pendingPaginationPrevKeys,
                                pendingPaginationTargetIndex,
                                pendingPaginationAnchorKey);
                pendingPaginationPrevKeys = Collections.emptySet();
                pendingPaginationTargetIndex = -1;
                pendingPaginationAnchorKey = "";
                if (targetIdx >= 0 && targetIdx < visible.size()) {
                    sourceFocus.put(
                            activeFilter, "global-result:" + visible.get(targetIdx).stableKey());
                    focusCardAt(targetIdx);
                }
            } else if (focusNewResults) {
                focusNewResults = false;
                boolean filterFocusedByUser =
                        userMovedRightPaneFocus
                                || (sourceFilters != null
                                        && sourceFilters.findFocus() != null
                                        && sourceFilters.findFocus() != filterButtons.get(""))
                                || (groupScopeBtn != null && groupScopeBtn.hasFocus());
                if (!filterFocusedByUser) {
                    focusCardAt(0);
                }
            } else if (hadWallFocus) {
                // Only re-anchor if focus stayed inside wall and needs exact key preservation.
                int idx = tvResultAdapter.indexOfTag(currentWallFocusTag);
                if (idx >= 0 && tvResultRecycler.findFocus() == null) {
                    focusCardAt(idx);
                }
            }
        }

        boolean localMore = available > shownLimit;
        boolean allTabBudgetExhausted = isCurrentAllTabBudgetExhausted(available);
        SourceResult next = nextPageSource(available);
        boolean showMoreBtn = localMore || next != null || pageRequests.get() != null;
        moreResults.setVisibility(showMoreBtn ? View.VISIBLE : View.GONE);
        moreResults.setEnabled(pageRequests.get() == null || localMore);
        moreResults.setText(
                localMore
                        ? "显示更多已取得结果 (" + (available - shownLimit) + ")"
                        : pageRequests.get() != null
                                ? "正在读取更多结果…"
                                : next != null && next.site.key.equals(pageFailureSource)
                                        ? pageFailureReason + " · 重试"
                                        : "读取来源更多结果");

        boolean limited = false;
        boolean anySourceHasMore = false;
        for (SourceResult r : results.values()) {
            if ((activeFilter.isEmpty() || activeFilter.equals(r.site.key)) && r.pages != null) {
                if (r.pages.limited) limited = true;
                if (r.pages.hasMore()) anySourceHasMore = true;
            }
        }
        boolean showHint =
                !localMore
                        && next == null
                        && (allTabBudgetExhausted || finished >= sourceCount)
                        && !visible.isEmpty();
        int currentGlobalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv());
        resultHint.setText(
                allTabBudgetExhausted && anySourceHasMore
                        ? "已达全部结果内存上限（" + currentGlobalCap + " 条），请切换到顶部具体来源继续加载更多"
                        : globalBudgetCapped && activeFilter.isEmpty()
                                ? "已按电视内存上限保留精选结果，可切换来源继续查找"
                                : limited ? "当前来源已达内存保留上限，请缩小关键词" : "已显示全部匹配结果");
        resultHint.setVisibility(showHint ? View.VISIBLE : View.GONE);
        tvFooterRow.setVisibility((showMoreBtn || showHint) ? View.VISIBLE : View.GONE);

        updateResultHeader();
        long renderElapsed = android.os.SystemClock.elapsedRealtime() - renderStart;
        totalRenderUiMs += renderElapsed;
        if (renderElapsed > maxRenderUiMs) maxRenderUiMs = renderElapsed;
    }

    private void bindEmptyOrErrorState() {
        SourceResult selected = results.get(activeFilter);
        boolean selectedDeferred =
                selected != null && selected.pages != null && selected.pages.hasMore();
        boolean allFailed = activeFilter.isEmpty() && allSourcesFailed();
        boolean doneAll = finished >= sourceCount && sourceCount > 0;

        boolean showRetryAll = false;
        boolean showRetryOne = false;

        if (sourceCount == 0) {
            emptyResult.setText(noSearchSourcesMessage());
        } else if (!activeFilter.isEmpty()) {
            if (selected == null) {
                emptyResult.setText("正在等待此来源的搜索结果…");
            } else if (selectedDeferred) {
                emptyResult.setText(
                        pageRequests.get() != null ? "正在读取此来源的后续分页…" : "当前页已过滤无关项，此来源仍有后续分页可继续查找。");
            } else if (selected.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED) {
                emptyResult.setText("此片源搜索需要完成网站验证码，暂时无法返回结果。可切换其他来源或重试。");
                showRetryOne = true;
            } else if (selected.outcome == SearchCoordinator.Outcome.FAILED) {
                emptyResult.setText("此源请求失败或返回无效响应，并非确认无内容。可重试或切换其他来源。");
                showRetryOne = true;
            } else if (selected.outcome == SearchCoordinator.Outcome.TIMEOUT) {
                emptyResult.setText("此源搜索超时，可单独重试。");
                showRetryOne = true;
            } else if (selected.outcome == SearchCoordinator.Outcome.BUSY) {
                emptyResult.setText("此源尚未完成，可单独重试。");
                showRetryOne = true;
            } else {
                emptyResult.setText("此来源已响应，但没有与“" + submitted + "”相关的结果。");
                showRetryOne = true;
            }
        } else {
            // "全部" filter active
            if (!doneAll) {
                emptyResult.setText(
                        "正在搜索"
                                + "全部 "
                                + sourceCount
                                + " 个来源（已完成 "
                                + finished
                                + "/"
                                + sourceCount
                                + "）…");
            } else if (allFailed) {
                emptyResult.setText("全部可用来源请求失败或超时，并非确认没有内容。请检查网络后重试。");
                showRetryAll = true;
            } else if (nextPageSource() != null) {
                emptyResult.setText("当前页没有可展示的结果，可继续查看后续分页。");
            } else {
                emptyResult.setText("未找到与“" + submitted + "”相关的片源结果，可尝试更换或缩短关键词。");
            }
        }

        if (retryAllBtn != null) {
            retryAllBtn.setVisibility(showRetryAll ? View.VISIBLE : View.GONE);
        }
        if (retrySource != null) {
            retrySource.setVisibility(showRetryOne ? View.VISIBLE : View.GONE);
            retrySource.setEnabled(retryCoordinator == null);
        }
    }

    private void renderLegacyResults() {
        if (resultGrid == null) return;
        long renderStart = android.os.SystemClock.elapsedRealtime();
        if (filterButtons.isEmpty()) renderFilters();
        renderPasses++;
        List<TvSearchMatcher.Hit> ranked = collectCurrentRankedHits();
        int available = ranked.size(), added = 0;
        boolean remaining = false;
        for (int i = 0; i < ranked.size(); i++) {
            if (i + 1 > shownLimit) continue;
            TvSearchMatcher.Hit hit = ranked.get(i);
            String key = hit.stableKey();
            if (displayed.contains(key)) continue;
            if (added >= 4) {
                remaining = true;
                continue;
            }
            if (displayed.size() % columns == 0 || lastRow == null) {
                lastRow = a.row();
                lastRow.setGravity(Gravity.TOP);
                lastRow.setClipChildren(false);
                resultGrid.addView(lastRow);
                for (int column = 0; column < columns; column++) {
                    LinearLayout.LayoutParams blank = new LinearLayout.LayoutParams(0, 1, 1);
                    blank.setMargins(a.dp(3), a.dp(3), a.dp(8), a.dp(13));
                    lastRow.addView(new View(a), blank);
                }
            }
            LinearLayout card = posterCards.get(key);
            if (card == null) {
                card = makeCard(hit.site, hit.video);
                posterCards.put(key, card);
            }
            if (card.getParent() instanceof ViewGroup)
                ((ViewGroup) card.getParent()).removeView(card);
            int column = displayed.size() % columns;
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
            cell.setMargins(a.dp(3), a.dp(3), a.dp(8), a.dp(13));
            if (column < lastRow.getChildCount()) {
                lastRow.removeViewAt(column);
                lastRow.addView(card, column, cell);
            } else {
                lastRow.addView(card, cell);
            }
            displayed.add(key);
            if (hit.site != null && hit.video != null) {
                displayedItems.add(new TvSearchBudget.ProtectedItem(hit.site.key, hit.video.id));
            }
            added++;
            if (focusNewResults) {
                card.requestFocus();
                focusNewResults = false;
            }
        }
        emptyResult.setVisibility(displayed.isEmpty() ? View.VISIBLE : View.GONE);
        if (displayed.isEmpty()) {
            bindEmptyOrErrorState();
        } else {
            if (retrySource != null) retrySource.setVisibility(View.GONE);
        }
        boolean localMore = available > shownLimit;
        boolean allTabBudgetExhausted = isCurrentAllTabBudgetExhausted(available);
        SourceResult next = nextPageSource(available);
        moreResults.setVisibility(
                localMore || next != null || pageRequests.get() != null ? View.VISIBLE : View.GONE);
        moreResults.setEnabled(pageRequests.get() == null || localMore);
        moreResults.setText(
                localMore
                        ? "显示更多已取得结果"
                        : pageRequests.get() != null
                                ? "正在读取更多结果…"
                                : next != null && next.site.key.equals(pageFailureSource)
                                        ? pageFailureReason + " · 重试"
                                        : "读取来源更多结果");
        if (allTabBudgetExhausted) {
            int currentGlobalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv());
            resultHint.setText("已达全部结果内存上限（" + currentGlobalCap + " 条），请切换到顶部具体来源继续加载更多");
        }
        resultHint.setVisibility(
                !remaining
                                && !localMore
                                && next == null
                                && (allTabBudgetExhausted || finished >= sourceCount)
                        ? View.VISIBLE
                        : View.GONE);
        if (!remaining && restoringResults) {
            restoringResults = false;
            View saved =
                    a.current == null || a.current.focus == null
                            ? null
                            : a.root.findViewWithTag(a.current.focus);
            if (saved != null) saved.requestFocus();
            final int scroll = savedResultScroll;
            final int serial = searchSerial;
            resultScroll.post(
                    () -> {
                        if (current() && serial == searchSerial) resultScroll.scrollTo(0, scroll);
                    });
        }
        long renderElapsed = android.os.SystemClock.elapsedRealtime() - renderStart;
        totalRenderUiMs += renderElapsed;
        if (renderElapsed > maxRenderUiMs) maxRenderUiMs = renderElapsed;
        if (remaining && pendingRender == null) {
            final int serial = searchSerial;
            pendingRender =
                    () -> {
                        pendingRender = null;
                        if (current() && serial == searchSerial) renderResults();
                    };
            a.ui.postDelayed(pendingRender, 16);
        }
    }

    private String sourceLabel(Cms.Site site) {
        String label = clean(site == null ? "" : site.name);
        return label.isEmpty() || label.contains("://") ? "未命名来源" : label;
    }

    private static String firstLineName(Cms.Video video) {
        if (video == null || video.lines.isEmpty() || video.lines.get(0) == null) return "";
        return video.lines.get(0).name;
    }

    private String formatCardMeta(Cms.Video video, Cms.Site site) {
        String year = video == null || video.year == null ? "" : video.year.trim();
        String rawRemarks = video == null || video.remarks == null ? "" : video.remarks.trim();
        String remarks =
                rawRemarks.replaceFirst(
                        "^(\\d{4}-\\d{2}-\\d{2})\\s+\\d{2}:\\d{2}(?::\\d{2})?$", "$1");
        StringBuilder sb = new StringBuilder();
        if (a.isTvDevice() && video != null && !video.lines.isEmpty()) {
            String line = TvSeriesScraper.cleanLineDisplayName(firstLineName(video));
            if (!line.isEmpty() && !line.contains("://") && !line.equals(sourceLabel(site))) {
                sb.append(line);
            }
            if (video.lines.size() > 1) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(video.lines.size()).append("条线路");
            }
        }
        if (!remarks.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(remarks);
        }
        if (site != null && site.isNetdiskSite() && video != null) {
            String lowerRemarks = remarks.toLowerCase(Locale.ROOT);
            String combined =
                    ((video.title == null ? "" : video.title)
                                    + " "
                                    + (video.tag == null ? "" : video.tag))
                            .toLowerCase(Locale.ROOT);
            String quality = "";
            if ((combined.contains("4k") || combined.contains("2160"))
                    && !lowerRemarks.contains("4k")
                    && !lowerRemarks.contains("2160")) {
                quality = "4K";
            } else if ((combined.contains("原盘")
                            || combined.contains("iso")
                            || combined.contains("bdmv"))
                    && !lowerRemarks.contains("原盘")) {
                quality = "原盘";
            } else if ((combined.contains("hdr") || combined.contains("臻彩"))
                    && !lowerRemarks.contains("hdr")
                    && !lowerRemarks.contains("臻彩")) {
                quality = "HDR";
            } else if ((combined.contains("杜比") || combined.contains("dovi"))
                    && !lowerRemarks.contains("杜比")) {
                quality = "杜比";
            }
            if (!quality.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(quality);
            }
        }
        if (!year.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(year);
        }
        if (!a.isTvDevice()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(sourceLabel(site));
        }
        return sb.toString();
    }

    private String formatNetdiskSpecLine(Cms.Video video) {
        if (video == null) return "";
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        String remarks = video.remarks == null ? "" : video.remarks.trim();
        if (!remarks.isEmpty()) tags.add(remarks);
        String combined =
                ((video.title == null ? "" : video.title)
                                + " "
                                + remarks
                                + " "
                                + (video.tag == null ? "" : video.tag))
                        .toLowerCase(Locale.ROOT);
        if (combined.contains("4k") || combined.contains("2160")) tags.add("4K超清");
        if (combined.contains("原盘") || combined.contains("iso") || combined.contains("bdmv")) {
            tags.add("原盘");
        }
        if (combined.contains("remux")) tags.add("REMUX");
        if (combined.contains("高码")) tags.add("高码率");
        if (combined.contains("臻彩") || combined.contains("hdr10")) tags.add("HDR");
        if (combined.contains("杜比") || combined.contains("dovi") || combined.contains("atmos")) {
            tags.add("杜比视界/全景声");
        }
        if (combined.contains("60fps") || combined.contains("60帧") || combined.contains("高帧")) {
            tags.add("60帧");
        }
        if (tags.isEmpty()) return "网盘资源（点击查看目录文件）";
        StringBuilder out = new StringBuilder();
        for (String tag : tags) {
            if (out.length() > 0) out.append(" · ");
            out.append(tag);
        }
        return out.toString();
    }

    /**
     * Pre-baked GPU-lightweight theme shared across all TV search poster cards. Eliminates per-card
     * {@code setClipToOutline(true)} stencil clipping, {@code GradientDrawable} stroke
     * tessellation, and full-poster bilinear scaling on Mali-450 GPUs while keeping crisp rounded
     * corners and Apple TV focus rings.
     */
    private static final class TvSearchArtTheme {
        final int artW, artH;
        final int cornerSizePx;
        final float strokePx;
        final Rect cornerSrcTl = new Rect();
        final Rect cornerSrcTr = new Rect();
        final Rect cornerSrcBl = new Rect();
        final Rect cornerSrcBr = new Rect();
        final Paint placeholderPaint = new Paint();
        final Paint idleRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint focusRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint badgeBgPaint = new Paint();
        final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.text.TextPaint sourcePaint =
                new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
        final float badgePadH, badgePadV, badgeMargin, badgeBoxH, badgeBaseline;
        final float artCornerRadiusPx;
        final Bitmap normalCornerAtlas;

        TvSearchArtTheme(MainActivity a, int artW, int artH) {
            this.artW = Math.max(1, artW);
            this.artH = Math.max(1, artH);
            int radius = Math.max(4, Math.min(a.dp(10), Math.min(this.artW, this.artH) / 3));
            this.cornerSizePx = radius;
            this.artCornerRadiusPx = radius;
            this.strokePx = Math.max(2f, a.dp(1.9f));

            cornerSrcTl.set(0, 0, radius, radius);
            cornerSrcTr.set(radius, 0, radius * 2, radius);
            cornerSrcBl.set(0, radius, radius, radius * 2);
            cornerSrcBr.set(radius, radius, radius * 2, radius * 2);

            placeholderPaint.setStyle(Paint.Style.FILL);
            placeholderPaint.setColor(0xff252c35);

            idleRimPaint.setStyle(Paint.Style.STROKE);
            idleRimPaint.setStrokeWidth(Math.max(1f, a.dp(0.8f)));
            idleRimPaint.setColor(0x1cffffff);

            focusRimPaint.setStyle(Paint.Style.STROKE);
            focusRimPaint.setStrokeWidth(this.strokePx);
            focusRimPaint.setColor(0xfff5f5f7);

            badgeBgPaint.setStyle(Paint.Style.FILL);
            badgeBgPaint.setColor(0xd010141c);

            float scaledDensity = a.getResources().getDisplayMetrics().scaledDensity;
            sourcePaint.setColor(0xffc5fff3);
            sourcePaint.setTypeface(Typeface.DEFAULT_BOLD);
            sourcePaint.setTextSize(11f * scaledDensity);
            badgeTextPaint.setColor(0xfffbbf24);
            badgeTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
            badgeTextPaint.setTextSize(10.5f * scaledDensity);
            Paint.FontMetrics fm = badgeTextPaint.getFontMetrics();
            this.badgePadH = a.dp(6);
            this.badgePadV = a.dp(2.5f);
            this.badgeMargin = a.dp(6);
            this.badgeBaseline = -fm.ascent;
            this.badgeBoxH = (fm.descent - fm.ascent) + badgePadV * 2f;

            this.normalCornerAtlas = buildCornerAtlas(radius, false);
        }

        private Bitmap buildCornerAtlas(int r, boolean withFocusRing) {
            int full = r * 2;
            Bitmap bmp = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.drawColor(BG_PAGE);
            Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            c.drawRoundRect(new RectF(0f, 0f, full, full), r, r, clearPaint);
            if (withFocusRing) {
                Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                ringPaint.setStyle(Paint.Style.STROKE);
                ringPaint.setStrokeWidth(strokePx);
                ringPaint.setColor(0xfff5f5f7);
                float hs = strokePx * 0.5f;
                float innerR = Math.max(1f, r - hs);
                c.drawRoundRect(new RectF(hs, hs, full - hs, full - hs), innerR, innerR, ringPaint);
            }
            return bmp;
        }
    }

    /**
     * Single leaf View replacing 5 nested poster/badge/clip/focus-ring Views per TV search card.
     */
    private static final class TvSearchPosterArtView extends View {
        TvSearchArtTheme t;
        final Paint posterPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        final Rect srcRect = new Rect();
        final RectF dstRect = new RectF();
        final RectF dstTl = new RectF();
        final RectF dstTr = new RectF();
        final RectF dstBl = new RectF();
        final RectF dstBr = new RectF();
        final RectF rimRect = new RectF();
        final RectF badgeRect = new RectF();
        Bitmap posterBitmap;
        boolean hasSrcRect;
        float focusProgress;
        String badgeText = "";
        final RectF sourceRect = new RectF();
        String sourceName = "", sourceText = "";

        TvSearchPosterArtView(MainActivity a, TvSearchArtTheme theme) {
            super(a);
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                setOutlineProvider(null);
            }
            applyThemeBounds(theme);
        }

        private void applyThemeBounds(TvSearchArtTheme theme) {
            this.t = theme;
            measureSource();
            dstRect.set(0f, 0f, t.artW, t.artH);
            float hs = t.strokePx * 0.5f;
            rimRect.set(hs, hs, t.artW - hs, t.artH - hs);
            float cs = t.cornerSizePx;
            dstTl.set(0f, 0f, cs, cs);
            dstTr.set(t.artW - cs, 0f, t.artW, cs);
            dstBl.set(0f, t.artH - cs, cs, t.artH);
            dstBr.set(t.artW - cs, t.artH - cs, t.artW, t.artH);
            if (!badgeText.isEmpty()) {
                float tw = t.badgeTextPaint.measureText(badgeText);
                float bw = tw + t.badgePadH * 2f;
                badgeRect.set(
                        t.artW - t.badgeMargin - bw,
                        t.badgeMargin,
                        t.artW - t.badgeMargin,
                        t.badgeMargin + t.badgeBoxH);
            }
            if (posterBitmap != null && !posterBitmap.isRecycled()) {
                recomputeSrcRect(posterBitmap);
            }
        }

        void updateTheme(TvSearchArtTheme theme) {
            if (theme == null || theme == this.t) return;
            applyThemeBounds(theme);
            requestLayout();
            invalidate();
        }

        private void recomputeSrcRect(Bitmap bmp) {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0) {
                hasSrcRect = false;
                return;
            }
            float targetRatio = (float) t.artW / (float) Math.max(1, t.artH);
            float bmpRatio = (float) bw / (float) bh;
            if (bmpRatio > targetRatio) {
                int cropW = Math.max(1, Math.min(bw, Math.round(bh * targetRatio)));
                int left = (bw - cropW) / 2;
                srcRect.set(left, 0, left + cropW, bh);
            } else {
                int cropH =
                        Math.max(1, Math.min(bh, Math.round(bw / Math.max(0.01f, targetRatio))));
                int top = (bh - cropH) / 2;
                srcRect.set(0, top, bw, top + cropH);
            }
            hasSrcRect = true;
        }

        void clearPoster() {
            posterBitmap = null;
            hasSrcRect = false;
            badgeText = "";
            sourceText = sourceName = "";
            focusProgress = 0f;
        }

        void setSourceName(String name) {
            if (name.equals(sourceName)) return;
            sourceName = name;
            measureSource();
            invalidate();
        }

        private void measureSource() {
            float width = Math.max(0f, t.artW - 2f * (t.badgeMargin + t.badgePadH));
            sourceText =
                    TextUtils.ellipsize(
                                    sourceName, t.sourcePaint, width, TextUtils.TruncateAt.MIDDLE)
                            .toString();
            float bottom = t.artH - t.badgeMargin;
            sourceRect.set(
                    t.badgeMargin,
                    bottom - t.badgeBoxH,
                    t.badgeMargin + t.badgePadH * 2 + t.sourcePaint.measureText(sourceText),
                    bottom);
        }

        void setBadgeText(String text) {
            String next = text == null ? "" : text;
            if (next.equals(badgeText)) return;
            badgeText = next;
            if (!badgeText.isEmpty()) {
                float tw = t.badgeTextPaint.measureText(badgeText);
                float bw = tw + t.badgePadH * 2f;
                badgeRect.set(
                        t.artW - t.badgeMargin - bw,
                        t.badgeMargin,
                        t.artW - t.badgeMargin,
                        t.badgeMargin + t.badgeBoxH);
            }
            invalidate();
        }

        void setFocusProgress(float p) {
            float clamped = Math.max(0f, Math.min(1f, p));
            if (Math.abs(clamped - this.focusProgress) < 0.002f) return;
            this.focusProgress = clamped;
            invalidate();
        }

        void setArtFocused(boolean focused) {
            setFocusProgress(focused ? 1f : 0f);
        }

        void setPosterBitmap(Bitmap bmp) {
            if (this.posterBitmap == bmp) return;
            if (bmp == null || bmp.isRecycled() || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) {
                this.posterBitmap = null;
                this.hasSrcRect = false;
                invalidate();
                return;
            }
            this.posterBitmap = bmp;
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            float targetRatio = (float) t.artW / (float) Math.max(1, t.artH);
            float bmpRatio = (float) bw / (float) bh;
            if (bmpRatio > targetRatio) {
                int cropW = Math.max(1, Math.min(bw, Math.round(bh * targetRatio)));
                int left = (bw - cropW) / 2;
                srcRect.set(left, 0, left + cropW, bh);
            } else {
                int cropH =
                        Math.max(1, Math.min(bh, Math.round(bw / Math.max(0.01f, targetRatio))));
                int top = (bh - cropH) / 2;
                srcRect.set(0, top, bw, top + cropH);
            }
            this.hasSrcRect = true;
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(t.artW, t.artH);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (posterBitmap != null && !posterBitmap.isRecycled() && hasSrcRect) {
                canvas.drawBitmap(posterBitmap, srcRect, dstRect, posterPaint);
            } else {
                canvas.drawRect(dstRect, t.placeholderPaint);
            }
            if (!badgeText.isEmpty()) {
                canvas.drawRect(badgeRect, t.badgeBgPaint);
                canvas.drawText(
                        badgeText,
                        badgeRect.left + t.badgePadH,
                        badgeRect.top + t.badgePadV + t.badgeBaseline,
                        t.badgeTextPaint);
            }
            if (!sourceText.isEmpty()) {
                canvas.drawRoundRect(sourceRect, t.badgePadH, t.badgePadH, t.badgeBgPaint);
                canvas.drawText(
                        sourceText,
                        sourceRect.left + t.badgePadH,
                        sourceRect.top + t.badgePadV + t.badgeBaseline,
                        t.sourcePaint);
            }
            Bitmap corners = t.normalCornerAtlas;
            if (corners != null && !corners.isRecycled()) {
                canvas.drawBitmap(corners, t.cornerSrcTl, dstTl, null);
                canvas.drawBitmap(corners, t.cornerSrcTr, dstTr, null);
                canvas.drawBitmap(corners, t.cornerSrcBl, dstBl, null);
                canvas.drawBitmap(corners, t.cornerSrcBr, dstBr, null);
            }
            float rimRadius = Math.max(1f, t.artCornerRadiusPx - t.strokePx * 0.5f);
            if (focusProgress < 0.995f) {
                t.idleRimPaint.setAlpha(Math.round(0x1c * (1f - focusProgress * 0.7f)));
                canvas.drawRoundRect(rimRect, rimRadius, rimRadius, t.idleRimPaint);
            }
            if (focusProgress > 0.005f) {
                t.focusRimPaint.setAlpha(Math.round(246f * focusProgress));
                canvas.drawRoundRect(rimRect, rimRadius, rimRadius, t.focusRimPaint);
            }
        }
    }

    /** Lightweight DiffUtil-backed RecyclerView adapter for TV 2:3 Apple TV poster wall. */
    private final class TvSearchPosterAdapter
            extends RecyclerView.Adapter<TvSearchPosterAdapter.CardHolder> {
        static final int VIEW_TYPE_POSTER = 0;
        static final int VIEW_TYPE_NETDISK_WIDE = 1;
        private final List<TvSearchMatcher.Hit> items = new ArrayList<>();
        private TvSearchArtTheme artTheme;
        private TvSearchArtTheme netdiskThumbTheme;

        private TvSearchArtTheme ensureArtTheme() {
            if (artTheme == null
                    || artTheme.artW != tvCardPosterWidthPx
                    || artTheme.artH != tvCardPosterHeightPx) {
                artTheme = new TvSearchArtTheme(a, tvCardPosterWidthPx, tvCardPosterHeightPx);
            }
            return artTheme;
        }

        private TvSearchArtTheme ensureNetdiskThumbTheme() {
            if (netdiskThumbTheme == null) {
                netdiskThumbTheme = new TvSearchArtTheme(a, a.dp(74), a.dp(106));
            }
            return netdiskThumbTheme;
        }

        @Override
        public int getItemViewType(int position) {
            return VIEW_TYPE_POSTER;
        }

        void refreshThemeAndSizes(RecyclerView rv) {
            TvSearchArtTheme theme = ensureArtTheme();
            if (rv == null) return;
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                RecyclerView.ViewHolder vh = rv.getChildViewHolder(child);
                if (vh instanceof CardHolder) {
                    CardHolder h = (CardHolder) vh;
                    if (h.isWide) continue;
                    h.posterArt.updateTheme(theme);
                    ViewGroup.LayoutParams pLp = h.posterArt.getLayoutParams();
                    if (pLp != null) {
                        pLp.width = tvCardPosterWidthPx;
                        pLp.height = tvCardPosterHeightPx;
                        h.posterArt.setLayoutParams(pLp);
                    }
                    ViewGroup.LayoutParams tLp = h.title.getLayoutParams();
                    if (tLp != null) {
                        tLp.width = tvCardPosterWidthPx;
                        h.title.setLayoutParams(tLp);
                    }
                    ViewGroup.LayoutParams mLp = h.meta.getLayoutParams();
                    if (mLp != null) {
                        mLp.width = tvCardPosterWidthPx;
                        h.meta.setLayoutParams(mLp);
                    }
                }
            }
            rv.requestLayout();
        }

        void clearAll() {
            int n = items.size();
            if (n == 0) return;
            items.clear();
            notifyItemRangeRemoved(0, n);
        }

        void submitList(final List<TvSearchMatcher.Hit> next) {
            final List<TvSearchMatcher.Hit> oldList = new ArrayList<>(items);
            final List<TvSearchMatcher.Hit> newList = next == null ? Collections.emptyList() : next;
            DiffUtil.DiffResult diff =
                    DiffUtil.calculateDiff(
                            new DiffUtil.Callback() {
                                @Override
                                public int getOldListSize() {
                                    return oldList.size();
                                }

                                @Override
                                public int getNewListSize() {
                                    return newList.size();
                                }

                                @Override
                                public boolean areItemsTheSame(int oldPos, int newPos) {
                                    return oldList.get(oldPos)
                                            .hitId()
                                            .equals(newList.get(newPos).hitId());
                                }

                                @Override
                                public boolean areContentsTheSame(int oldPos, int newPos) {
                                    TvSearchMatcher.Hit o = oldList.get(oldPos);
                                    TvSearchMatcher.Hit n = newList.get(newPos);
                                    return TextUtils.equals(o.video.title, n.video.title)
                                            && TextUtils.equals(o.video.year, n.video.year)
                                            && TextUtils.equals(o.video.remarks, n.video.remarks)
                                            && TextUtils.equals(o.video.tag, n.video.tag)
                                            && TextUtils.equals(o.video.poster, n.video.poster)
                                            && o.video.lines.size() == n.video.lines.size()
                                            && TextUtils.equals(
                                                    firstLineName(o.video), firstLineName(n.video))
                                            && TextUtils.equals(o.site.name, n.site.name);
                                }
                            },
                            true);
            items.clear();
            items.addAll(newList);
            diff.dispatchUpdatesTo(this);
        }

        int indexOfTag(String fullTag) {
            if (fullTag == null) return -1;
            for (int i = 0; i < items.size(); i++) {
                if (("global-result:" + items.get(i).stableKey()).equals(fullTag)) return i;
            }
            return -1;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public CardHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            if (viewType == VIEW_TYPE_NETDISK_WIDE) {
                LinearLayout card = a.row();
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setClipChildren(true);
                card.setClipToPadding(false);
                card.setPadding(a.dp(10), a.dp(10), a.dp(12), a.dp(10));
                GradientDrawable wideBg = new GradientDrawable();
                wideBg.setCornerRadius(a.dp(10));
                wideBg.setColor(0xaa161c26);
                card.setBackground(wideBg);
                card.setFocusable(true);
                card.setFocusableInTouchMode(true);
                card.setClickable(true);
                UiCompat.setDefaultFocusHighlightEnabled(card, false);

                TvSearchArtTheme thumbTheme = ensureNetdiskThumbTheme();
                TvSearchPosterArtView posterArt = new TvSearchPosterArtView(a, thumbTheme);
                LinearLayout.LayoutParams posterLp =
                        new LinearLayout.LayoutParams(thumbTheme.artW, thumbTheme.artH);
                card.addView(posterArt, posterLp);

                LinearLayout infoCol = a.vertical();
                LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
                colLp.leftMargin = a.dp(12);
                card.addView(infoCol, colLp);

                TextView title = a.text("", 14f, 0xffeef4fc);
                title.setTypeface(null, Typeface.BOLD);
                title.setMaxLines(3);
                title.setEllipsize(TextUtils.TruncateAt.END);
                title.setLineSpacing(a.dp(1.5f), 1f);
                title.setIncludeFontPadding(false);
                infoCol.addView(title, new LinearLayout.LayoutParams(-1, -2));

                TextView specs = a.text("", 12f, 0xfffbbf24);
                specs.setTypeface(null, Typeface.BOLD);
                specs.setMaxLines(2);
                specs.setEllipsize(TextUtils.TruncateAt.END);
                specs.setIncludeFontPadding(false);
                LinearLayout.LayoutParams specsLp = new LinearLayout.LayoutParams(-1, -2);
                specsLp.topMargin = a.dp(5);
                infoCol.addView(specs, specsLp);

                TextView meta = a.text("", 11.5f, TEXT_MUTED);
                meta.setSingleLine(true);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                meta.setIncludeFontPadding(false);
                LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
                metaLp.topMargin = a.dp(4);
                infoCol.addView(meta, metaLp);

                RecyclerView.LayoutParams cellLp =
                        new RecyclerView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                cellLp.setMargins(a.dp(3), a.dp(2), a.dp(3), a.dp(6));
                card.setLayoutParams(cellLp);

                return new CardHolder(card, wideBg, posterArt, title, specs, meta, true);
            }

            LinearLayout card = a.vertical();
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setPadding(a.dp(6), a.dp(9), a.dp(6), a.dp(7));
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(card, false);

            final TvSearchArtTheme artTheme = ensureArtTheme();
            TvSearchPosterArtView posterArt = new TvSearchPosterArtView(a, artTheme);
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                posterArt.setOutlineProvider(
                        new android.view.ViewOutlineProvider() {
                            @Override
                            public void getOutline(View view, android.graphics.Outline outline) {
                                int w = Math.max(1, view.getWidth());
                                int h = Math.max(1, view.getHeight());
                                outline.setRoundRect(0, 0, w, h, artTheme.cornerSizePx);
                                outline.setAlpha(0.74f);
                            }
                        });
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    posterArt.setOutlineAmbientShadowColor(0x99000000);
                    posterArt.setOutlineSpotShadowColor(0xc4000000);
                }
            }
            LinearLayout.LayoutParams posterLp =
                    new LinearLayout.LayoutParams(tvCardPosterWidthPx, tvCardPosterHeightPx);
            posterLp.gravity = Gravity.CENTER_HORIZONTAL;
            card.addView(posterArt, posterLp);

            TextView title = a.text("", 13.5f, 0xffd7e0ec);
            title.setTypeface(null, Typeface.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setLineSpacing(a.dp(1.5f), 1f);
            title.setIncludeFontPadding(false);
            LinearLayout.LayoutParams titleLp =
                    new LinearLayout.LayoutParams(tvCardPosterWidthPx, -2);
            titleLp.topMargin = a.dp(7);
            card.addView(title, titleLp);

            TextView meta = a.text("", 11.5f, TEXT_MUTED);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            meta.setIncludeFontPadding(false);
            LinearLayout.LayoutParams metaLp =
                    new LinearLayout.LayoutParams(tvCardPosterWidthPx, -2);
            metaLp.topMargin = a.dp(3);
            card.addView(meta, metaLp);

            RecyclerView.LayoutParams cellLp =
                    new RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            cellLp.setMargins(0, 0, 0, a.dp(3));
            card.setLayoutParams(cellLp);

            return new CardHolder(card, null, posterArt, title, null, meta, false);
        }

        @Override
        public void onBindViewHolder(final CardHolder holder, int position) {
            final TvSearchMatcher.Hit hit = items.get(position);
            final Cms.Site site = hit.site;
            final Cms.Video video = hit.video;
            final String cardTag = "global-result:" + hit.stableKey();

            holder.boundKey = hit.stableKey();
            final int seq = ++holder.bindSeq;
            holder.itemView.setTag(cardTag);
            holder.title.setText(video.title == null ? "" : video.title);
            String origin = sourceLabel(site);
            String metadata = formatCardMeta(video, site);
            holder.posterArt.setSourceName(origin);
            holder.meta.setText(metadata);
            if (holder.specs != null) {
                holder.specs.setText(formatNetdiskSpecLine(video));
            }
            holder.itemView.setContentDescription(
                    (video.title == null ? "" : video.title) + " 来源 " + origin + " " + metadata);

            final int artW = holder.isWide ? ensureNetdiskThumbTheme().artW : tvCardPosterWidthPx;
            final int artH = holder.isWide ? ensureNetdiskThumbTheme().artH : tvCardPosterHeightPx;
            final int scope = searchArtworkScope;
            ImageLoader.unbindBitmapTarget(holder.posterArt);
            Bitmap cached = ImageLoader.cachedPosterBitmap(a, video.poster, artW, artH);
            holder.posterArt.setPosterBitmap(cached);
            if (cached == null && video.poster != null && !video.poster.isEmpty()) {
                ImageLoader.loadPosterBitmap(
                        a,
                        video.poster,
                        artW,
                        artH,
                        pageTicket,
                        scope,
                        holder.posterArt,
                        bmp -> {
                            if (current()
                                    && holder.bindSeq == seq
                                    && scope == searchArtworkScope
                                    && !ImageLoader.isScopeCancelled(scope)) {
                                holder.posterArt.setPosterBitmap(bmp);
                            }
                        });
            }

            // Show immediate / RAM-cached Douban rating with zero background HTTP thread storm
            // during active TV remote browsing.
            String badgeLabel = "";
            if (!SourceController.isConfigOrNetdiskActionCard(site, video)) {
                double score = DoubanScoreRepository.extractImmediateScore(video);
                if (score < 2.0 && !a.privateMode) {
                    String lookupKey =
                            DoubanScoreRepository.normalizeLookupKey(video.title, video.year);
                    DoubanScoreRepository.CacheEntry entry =
                            DoubanScoreRepository.getCached(a, lookupKey);
                    if (entry != null && entry.score >= 2.0) {
                        score = entry.score;
                    }
                }
                if (score >= 2.0) {
                    badgeLabel = DoubanScoreRepository.formatBadgeText(score);
                }
            }
            holder.posterArt.setBadgeText(badgeLabel);

            holder.applyFocusVisual(holder.itemView.hasFocus(), false);

            final String query = submitted;
            holder.itemView.setOnClickListener(
                    v -> {
                        if (!current()) return;
                        if (!a.isSiteEnabledInMultiSource(site.key)) {
                            a.toast("该片源所属订阅已停用，请先重新启用来源");
                            return;
                        }
                        sourceFocus.put(activeFilter, cardTag);
                        rememberSourcePosition();
                        saveHistory(query);
                        if (query != null
                                && !query.trim().isEmpty()
                                && (video.searchQuery == null
                                        || video.searchQuery.trim().isEmpty())) {
                            video.searchQuery = query.trim();
                        }
                        a.openListing(site, video);
                    });
            holder.itemView.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (holder.pendingPrefetch != null) {
                            v.removeCallbacks(holder.pendingPrefetch);
                            holder.pendingPrefetch = null;
                        }
                        if (focused) {
                            sourceFocus.put(activeFilter, cardTag);
                            deferPendingPhoneticLearn();
                            if (!a.reduced && a.isSiteEnabledInMultiSource(site.key)) {
                                Runnable prefetchTask =
                                        () -> {
                                            holder.pendingPrefetch = null;
                                            if (current()
                                                    && v.hasFocus()
                                                    && holder.bindSeq == seq
                                                    && a.isSiteEnabledInMultiSource(site.key)) {
                                                SourceController.prefetchDetail(a, site, video);
                                            }
                                        };
                                holder.pendingPrefetch = prefetchTask;
                                v.postDelayed(prefetchTask, 260);
                            }
                        } else if (deferredRerankPending && tvResultRecycler != null) {
                            tvResultRecycler.post(
                                    () -> {
                                        if (current()
                                                && deferredRerankPending
                                                && focusedTag(tvResultRecycler) == null) {
                                            renderTvResults();
                                        }
                                    });
                        }
                        holder.applyFocusVisual(focused, !a.reduced);
                    });
            holder.itemView.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        int pos = holder.getBindingAdapterPosition();
                        if (pos == RecyclerView.NO_POSITION) return false;
                        GridLayoutManager.SpanSizeLookup ssl =
                                tvResultLayout != null ? tvResultLayout.getSpanSizeLookup() : null;
                        int spanIdx =
                                ssl != null ? ssl.getSpanIndex(pos, columns) : (pos % columns);
                        int spanSize = ssl != null ? ssl.getSpanSize(pos) : 1;
                        int groupIdx =
                                ssl != null ? ssl.getSpanGroupIndex(pos, columns) : (pos / columns);
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && groupIdx == 0) {
                            if (sourceFilters != null
                                    && sourceFilters.isShown()
                                    && focusActiveFilterPill()) return true;
                            if (suggestionScroll != null
                                    && suggestionScroll.getVisibility() == View.VISIBLE
                                    && titleSuggestions != null) {
                                View firstSug = findFirstFocusable(titleSuggestions);
                                if (firstSug != null) {
                                    firstSug.requestFocus();
                                    return true;
                                }
                            }
                            return focusActiveFilterPill();
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && spanIdx == 0) {
                            return restoreLeftFocus();
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                && (spanIdx + spanSize >= columns || pos == items.size() - 1)) {
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            int lastGroup =
                                    ssl != null
                                            ? ssl.getSpanGroupIndex(items.size() - 1, columns)
                                            : ((items.size() - 1) / columns);
                            if (groupIdx >= lastGroup
                                    && moreResults != null
                                    && moreResults.getVisibility() == View.VISIBLE) {
                                moreResults.requestFocus();
                                return true;
                            }
                        }
                        return false;
                    });
        }

        @Override
        public void onViewRecycled(CardHolder holder) {
            super.onViewRecycled(holder);
            holder.bindSeq++;
            if (holder.pendingPrefetch != null) {
                holder.itemView.removeCallbacks(holder.pendingPrefetch);
                holder.pendingPrefetch = null;
            }
            holder.stopFocusSpring();
            ImageLoader.unbindBitmapTarget(holder.posterArt);
            holder.posterArt.clearPoster();
            holder.itemView.setOnClickListener(null);
            holder.itemView.setOnFocusChangeListener(null);
            holder.itemView.setOnKeyListener(null);
        }

        final class CardHolder extends RecyclerView.ViewHolder {
            final GradientDrawable wideBg;
            final TvSearchPosterArtView posterArt;
            final TextView title;
            final TextView specs;
            final TextView meta;
            final boolean isWide;
            final MotionSpring liftProgress = new MotionSpring(0f, 17.5f, 0.002f);
            MotionLoop.Step liftStep;
            String boundKey = "";
            int bindSeq;
            Runnable pendingPrefetch;

            CardHolder(
                    View itemView,
                    GradientDrawable wideBg,
                    TvSearchPosterArtView posterArt,
                    TextView title,
                    TextView specs,
                    TextView meta,
                    boolean isWide) {
                super(itemView);
                this.wideBg = wideBg;
                this.posterArt = posterArt;
                this.title = title;
                this.specs = specs;
                this.meta = meta;
                this.isWide = isWide;
            }

            void stopFocusSpring() {
                if (liftStep != null) {
                    MotionLoop.remove(liftStep);
                    liftStep = null;
                }
            }

            void applyLiftProgress(float p) {
                float clamped = Math.max(0f, Math.min(1f, p));
                float scale = 1f + 0.062f * clamped;
                posterArt.setScaleX(scale);
                posterArt.setScaleY(scale);
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    float tz = a.dp(4) * clamped;
                    if (Math.abs(posterArt.getTranslationZ() - tz) > 0.05f) {
                        posterArt.setTranslationZ(tz);
                    }
                    if (Math.abs(itemView.getTranslationZ() - tz) > 0.05f) {
                        itemView.setTranslationZ(tz);
                    }
                }
                posterArt.setFocusProgress(clamped);
                title.setTextColor(FocusMotion.lerpColor(0xff9aa5b5, 0xfff5f5f7, clamped));
                meta.setTextColor(FocusMotion.lerpColor(TEXT_MUTED, 0xffc6d4e6, clamped));
                float ty = a.dp(4f) * clamped;
                title.setTranslationY(ty);
                meta.setTranslationY(ty);
            }

            void applyFocusVisual(boolean focused, boolean animate) {
                if (wideBg != null) {
                    stopFocusSpring();
                    posterArt.setArtFocused(focused);
                    wideBg.setColor(focused ? 0xff1e2634 : 0xaa161c26);
                    wideBg.setStroke(
                            focused ? Math.max(2, a.dp(1.8f)) : 0,
                            focused ? TvV17Theme.FOCUS : Color.TRANSPARENT);
                    title.setTextColor(focused ? 0xfff5f5f7 : 0xff9aa5b5);
                    if (specs != null) {
                        specs.setTextColor(focused ? 0xfffde68a : 0xfffbbf24);
                    }
                    meta.setTextColor(focused ? 0xffc6d4e6 : TEXT_MUTED);
                    return;
                }
                boolean reduced = a.reduced;
                float targetP = (!reduced && focused) ? 1f : 0f;
                posterArt.animate().cancel();
                title.animate().cancel();
                meta.animate().cancel();
                if (!animate || reduced || !posterArt.isAttachedToWindow()) {
                    stopFocusSpring();
                    liftProgress.snap(targetP);
                    applyLiftProgress(targetP);
                    if (reduced && focused) {
                        posterArt.setFocusProgress(1f);
                        title.setTextColor(0xfff5f5f7);
                        meta.setTextColor(0xffc6d4e6);
                    }
                } else {
                    liftProgress.target(targetP);
                    if (!liftProgress.step(0f)) {
                        stopFocusSpring();
                        applyLiftProgress(liftProgress.value);
                    } else {
                        applyLiftProgress(liftProgress.value);
                        if (liftStep == null) {
                            liftStep =
                                    dt -> {
                                        if (!posterArt.isAttachedToWindow()) {
                                            liftStep = null;
                                            return false;
                                        }
                                        boolean moving = liftProgress.step(dt);
                                        applyLiftProgress(liftProgress.value);
                                        if (!moving) liftStep = null;
                                        return moving;
                                    };
                            MotionLoop.add(liftStep);
                        }
                    }
                }
            }
        }
    }

    LinearLayout makeCard(final Cms.Site site, final Cms.Video video) {
        LinearLayout card = a.vertical();
        card.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(8));
        ImageView poster = new ImageView(a);
        if (a.isTvDevice()) TvV17PosterCard.artwork(a, poster);
        else {
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            poster.setBackground(a.bg(0xff25252a, 9));
            poster.setClipToOutline(true);
        }
        int posterWidth = 110;
        LinearLayout.LayoutParams posterSize =
                new LinearLayout.LayoutParams(a.dp(posterWidth), a.dp(posterWidth * 3 / 2));
        posterSize.gravity = Gravity.CENTER_HORIZONTAL;
        boolean badge = !SourceController.isConfigOrNetdiskActionCard(site, video);
        int scope = searchArtworkScope;
        FrameLayout posterWrap =
                TvV17PosterCard.wrapArtworkWithDoubanBadge(a, poster, video, badge, scope);
        card.addView(posterWrap, posterSize);
        ImageLoader.poster(a, video.poster, poster, false, scope);
        TextView title = a.text(video.title, 14, MainActivity.WHITE);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(a.dp(2), a.dp(6), 0, 0);
        card.addView(title);
        TextView origin = a.text(formatCardMeta(video, site), 11, MainActivity.MUTED);
        origin.setSingleLine(true);
        origin.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(origin);
        final String cardResultKey = TvSearchMatcher.stableKey(site.key, video.id);
        card.setTag("global-result:" + cardResultKey);
        card.setFocusable(a.isTvDevice());
        card.setFocusableInTouchMode(a.isTvDevice());
        card.setClickable(true);
        if (a.isTvDevice()) TvV17PosterCard.focus(a, card, title, false);
        a.pressFeedback(card);
        final String query = submitted;
        card.setOnClickListener(
                view -> {
                    if (!current()) return;
                    if (!a.isSiteEnabledInMultiSource(site.key)) {
                        a.toast("该片源所属订阅已停用，请先重新启用来源");
                        return;
                    }
                    saveHistory(query);
                    if (query != null
                            && !query.trim().isEmpty()
                            && (video.searchQuery == null || video.searchQuery.trim().isEmpty())) {
                        video.searchQuery = query.trim();
                    }
                    a.openListing(site, video);
                });
        card.setOnFocusChangeListener(
                (view, selected) -> {
                    if (selected) sourceFocus.put(activeFilter, String.valueOf(card.getTag()));
                    if (a.isTvDevice()) TvV17PosterCard.focus(a, card, title, selected);
                    else
                        FocusMotion.style(
                                a,
                                card,
                                selected,
                                Color.TRANSPARENT,
                                0xff393940,
                                11,
                                MainActivity.WHITE,
                                MainActivity.WHITE,
                                true,
                                1.035f);
                });
        return card;
    }

    String focusedTag(ViewGroup group) {
        if (group == null) return null;
        View focus = a.getCurrentFocus();
        if (focus == null || focus.getTag() == null) return null;
        View parent = focus;
        while (parent != null) {
            if (parent == group) return String.valueOf(focus.getTag());
            if (!(parent.getParent() instanceof View)) break;
            parent = (View) parent.getParent();
        }
        return null;
    }

    String clean(String title) {
        return title == null
                ? "来源"
                : title.replaceAll("[\\p{So}\\p{Cs}]", "").replace('┃', ' ').trim();
    }

    private final Object qrLock = new Object();
    private static String cachedQrKey = "";
    private static Bitmap cachedQrBitmap;

    String ensureQrServer(boolean forceRefresh) throws Exception {
        synchronized (qrLock) {
            if (!forceRefresh
                    && qrServer != null
                    && !qrServer.expired()
                    && qrAddress != null
                    && !qrAddress.isEmpty()) {
                return qrAddress;
            }
            closeQrServer();
            String ip = PhoneConfigDialog.lanAddress();
            final int generation = qrGeneration;
            qrServer =
                    new SearchInputServer(
                            new SearchInputServer.Listener() {
                                @Override
                                public void onKeyword(String keyword, boolean submitNow) {
                                    a.ui.post(
                                            () -> {
                                                if (!current()
                                                        || keyboard == null
                                                        || generation != qrGeneration
                                                        || qrServer == null
                                                        || qrServer.expired()) return;
                                                if (submitNow) {
                                                    if (qrDialog != null && qrDialog.isShowing()) {
                                                        qrDialog.dismiss();
                                                    }
                                                    TvQrInputHelper.dismissActive();
                                                }
                                                imeDraft.clear();
                                                keyboard.set(keyword == null ? "" : keyword);
                                                changed();
                                                if (submitNow
                                                        && keyword != null
                                                        && !keyword.isEmpty()) {
                                                    submit(true);
                                                    a.toast("已接收手机输入：" + keyword);
                                                } else if (keyword == null || keyword.isEmpty()) {
                                                    a.toast("已清空电视搜索框");
                                                } else {
                                                    a.toast("已同步文字：" + keyword);
                                                }
                                            });
                                }

                                @Override
                                public List<String> recentKeywords() {
                                    return !current() || generation != qrGeneration || a.privateMode
                                            ? Collections.emptyList()
                                            : history();
                                }

                                @Override
                                public String currentKeyword() {
                                    return !current()
                                                    || generation != qrGeneration
                                                    || keyboard == null
                                            ? ""
                                            : keyboard.query().trim();
                                }
                            });
            qrAddress = qrServer.address(ip);
            return qrAddress;
        }
    }

    String currentRemoteQuery() {
        return !current() || keyboard == null ? "" : keyboard.query().trim();
    }

    void triggerVoiceSearch() {
        if (!current()) return;
        if (imeActive) {
            finishSystemIme(false);
            hideSystemIme();
        }
        a.launchVoiceSearch(this::applyVoiceSearch);
    }

    void applyVoiceSearch(String query) {
        if (!current() || keyboard == null) return;
        String safe = TvExternalSearch.normalizeVoiceTranscript(query);
        if (safe.isEmpty()) return;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
            qrDialog = null;
        }
        TvQrInputHelper.dismissActive();
        if (imeActive) {
            finishSystemIme(false);
            hideSystemIme();
        }
        imeDraft.clear();
        keyboard.set(safe);
        changed();
        submit(true);
        a.toast("语音搜索：" + safe);
    }

    void applyExternalSearch(String query) {
        if (!current() || keyboard == null) return;
        String safe = SearchInputServer.sanitizeKeyword(query);
        if (safe.isEmpty()) return;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
            qrDialog = null;
        }
        TvQrInputHelper.dismissActive();
        if (imeActive) {
            finishSystemIme(false);
            hideSystemIme();
        }
        imeDraft.clear();
        keyboard.set(safe);
        changed();
        submit(true);
    }

    void applyRemoteSearch(String query, boolean autoSearch) {
        if (!current() || keyboard == null) return;
        String safe = query == null ? "" : query;
        if (autoSearch) {
            if (qrDialog != null && qrDialog.isShowing()) {
                qrDialog.dismiss();
            }
            TvQrInputHelper.dismissActive();
        }
        imeDraft.clear();
        keyboard.set(safe);
        changed();
        if (autoSearch && !safe.isEmpty()) {
            submit(true);
            a.toast("已接收手机遥控搜索：" + safe);
        } else if (safe.isEmpty()) {
            a.toast("已清空电视搜索框");
        } else {
            a.toast("已同步搜索词：" + safe);
        }
    }

    Bitmap createQrBitmap(String content, int sizePx) throws Exception {
        int px = Math.max(96, sizePx);
        String key = content + "|" + px;
        synchronized (qrLock) {
            if (key.equals(cachedQrKey) && cachedQrBitmap != null && !cachedQrBitmap.isRecycled()) {
                return cachedQrBitmap;
            }
        }
        BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, px, px);
        int[] pixels = new int[px * px];
        for (int y = 0; y < px; y++) {
            for (int x = 0; x < px; x++) {
                pixels[y * px + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888);
        synchronized (qrLock) {
            cachedQrKey = key;
            cachedQrBitmap = bmp;
        }
        return bmp;
    }

    void showQrDialog(boolean forceRefresh) {
        if (!current()) return;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
            qrDialog = null;
        }
        try {
            String address = ensureQrServer(forceRefresh);
            LinearLayout panel = a.vertical();
            panel.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView note =
                    a.text(
                            "手机与电视连接同一局域网，用手机相机或浏览器扫码即可直接输入中文、英文或拼音并推送到电视全站搜索。",
                            14,
                            MainActivity.MUTED);
            note.setLineSpacing(a.dp(4), 1f);
            panel.addView(note);
            a.gap(panel, 12);
            int qrSize = a.dp(186);
            ImageView qr = new ImageView(a);
            qr.setTag("search-qr-dialog-image");
            qr.setContentDescription("手机扫码输入搜索词二维码");
            qr.setImageBitmap(createQrBitmap(address, qrSize));
            qr.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
            qr.setBackground(a.bg(Color.WHITE, 12));
            panel.addView(qr, new LinearLayout.LayoutParams(qrSize + a.dp(16), qrSize + a.dp(16)));
            TextView url = a.text(address, 12, 0xff7cb8ff);
            url.setTag("search-qr-dialog-address");
            url.setGravity(Gravity.CENTER);
            url.setPadding(0, a.dp(10), 0, a.dp(4));
            panel.addView(url);
            panel.addView(a.text("二维码 10 分钟内有效 · 退出搜索页后自动停止监听", 12, MainActivity.MUTED));
            qrDialog =
                    new AppDialog.Builder(a)
                            .setTitle("手机扫码输入搜索词")
                            .setView(panel)
                            .setPositiveButton("刷新二维码", (d, w) -> showQrDialog(true))
                            .setNegativeButton("关闭", null)
                            .create();
            qrDialog.show();
            if (qrDialog.getButton(-2) != null) qrDialog.getButton(-2).requestFocus();
        } catch (Exception error) {
            a.toast("未检测到局域网连接，请确认电视已连接 Wi-Fi 或有线网络");
        }
    }

    void closeQrServer() {
        synchronized (qrLock) {
            qrGeneration++;
            if (qrServer != null) {
                qrServer.close();
                qrServer = null;
            }
            qrAddress = "";
        }
    }

    void showHistory() {
        if (!current()) return;
        if (a.isTvDevice()) {
            showTvHistory();
            return;
        }
        resultBody.removeAllViews();
        resultBody.addView(a.text("最近搜索", 17, MainActivity.WHITE));
        List<String> history = history();
        if (history.isEmpty()) {
            TextView hint =
                    a.text(
                            a.privateMode ? "隐私模式已开启，不保存也不显示历史搜索词。" : "输入片名或关键词搜索，结果按各片源返回的顺序展示。",
                            15,
                            MainActivity.MUTED);
            hint.setLineSpacing(a.dp(6), 1);
            hint.setPadding(0, a.dp(18), 0, 0);
            resultBody.addView(hint);
            return;
        }
        for (final String value : history) {
            Button recent =
                    a.navButton(
                            value,
                            "search-history:" + value,
                            () -> {
                                if (!current()) return;
                                imeDraft.clear();
                                keyboard.set(value);
                                changed();
                                submit();
                            });
            a.addButton(resultBody, recent);
        }
        Button clear =
                a.navButton(
                        "清除搜索记录",
                        "search-clear-history",
                        () -> {
                            if (!current()) return;
                            a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                            showHistory();
                        });
        a.addButton(resultBody, clear);
    }

    private List<Cms.Video> collectTvHotRecommendations() {
        TvCuratedHome.Catalog catalog = TvCuratedHome.peekOrSeed(a.privateMode ? null : a);
        List<Cms.Video> merged = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (catalog != null) {
            List<Cms.Video>[] pools =
                    new List[] {
                        catalog.hotDramas, catalog.hotMovies, catalog.hotAnime, catalog.hotVariety
                    };
            for (int round = 0; round < 3 && merged.size() < 8; round++) {
                for (List<Cms.Video> pool : pools) {
                    if (merged.size() >= 8) break;
                    if (pool == null || round >= pool.size()) continue;
                    Cms.Video v = pool.get(round);
                    if (v != null && v.title != null && !v.title.trim().isEmpty()) {
                        String key = TvSearchMatcher.normalizeStrict(v.title);
                        if (!key.isEmpty() && seen.add(key)) merged.add(v);
                    }
                }
            }
            for (List<Cms.Video> pool : pools) {
                if (pool == null) continue;
                for (Cms.Video v : pool) {
                    if (merged.size() >= 8) break;
                    if (v != null && v.title != null && !v.title.trim().isEmpty()) {
                        String key = TvSearchMatcher.normalizeStrict(v.title);
                        if (!key.isEmpty() && seen.add(key)) merged.add(v);
                    }
                }
            }
        }
        return merged;
    }

    private void showTvLiveSuggestions(final String query, List<String> titles) {
        if (!a.isTvDevice() || tvRecentContainer == null || !submitted.isEmpty()) return;
        String trimmedQuery = query == null ? "" : query.trim();
        if (trimmedQuery.isEmpty()) {
            showTvHistory();
            return;
        }
        showingTvLiveSuggestions = true;
        if (tvResultRecycler != null) tvResultRecycler.setVisibility(View.GONE);
        if (tvStateContainer != null) tvStateContainer.setVisibility(View.GONE);
        if (tvFooterRow != null) tvFooterRow.setVisibility(View.GONE);
        syncFilterBarVisibility(false);
        if (tvRecentScroll != null) {
            tvRecentScroll.setVisibility(View.VISIBLE);
            tvRecentScroll.scrollTo(0, 0);
        }
        tvRecentContainer.removeAllViews();
        tvRecentContainer.setVisibility(View.VISIBLE);
        if (tvHeaderTitle != null) {
            tvHeaderTitle.setText("猜你想搜");
        }
        if (tvHeaderMeta != null) {
            int count = titles == null ? 0 : titles.size();
            tvHeaderMeta.setText(
                    count > 0
                            ? ("实时联想 · " + count + " 条")
                            : (suggestionUiCallbackPending ? "正在联想…" : "实时联想"));
        }

        LinearLayout head = a.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView headTitle = a.text("联想词列表", 14.5f, TEXT_PRIMARY);
        headTitle.setTypeface(null, Typeface.BOLD);
        headTitle.setIncludeFontPadding(false);
        head.addView(headTitle, new LinearLayout.LayoutParams(-2, -2));
        TextView headSub = a.text("  ·  按确认立即全源搜索（对应 TVBox / OK影视联想）", 11.5f, TEXT_MUTED);
        headSub.setSingleLine(true);
        headSub.setEllipsize(TextUtils.TruncateAt.END);
        headSub.setIncludeFontPadding(false);
        head.addView(headSub, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(-1, -2);
        hLp.bottomMargin = a.dp(10);
        tvRecentContainer.addView(head, hLp);

        int count = titles == null ? 0 : Math.min(12, titles.size());
        final int cols = 2;
        LinearLayout row = null;
        for (int i = 0; i < count; i++) {
            final String title = titles.get(i);
            final boolean rowStart = (i % cols == 0);
            if (rowStart) {
                row = a.row();
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                rl.bottomMargin = a.dp(8);
                tvRecentContainer.addView(row, rl);
            }
            final LinearLayout tile = a.row();
            tile.setTag("search-suggest-item:" + title);
            tile.setGravity(Gravity.CENTER_VERTICAL);
            tile.setPadding(a.dp(13), a.dp(10), a.dp(13), a.dp(10));
            tile.setFocusable(true);
            tile.setFocusableInTouchMode(true);
            tile.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(tile, false);
            final GradientDrawable tileBg = new GradientDrawable();
            tileBg.setColor(BG_HOT_CARD);
            tileBg.setCornerRadius(a.dp(12));
            tile.setBackground(tileBg);

            final int rankNum = i + 1;
            final int rankIdleColor = rankNum <= 3 ? 0xfff5c16c : TEXT_MUTED;
            final TextView rankView =
                    a.text(String.format(Locale.ROOT, "%02d", rankNum), 13f, rankIdleColor);
            rankView.setTypeface(null, Typeface.BOLD);
            rankView.setIncludeFontPadding(false);
            LinearLayout.LayoutParams rkLp = new LinearLayout.LayoutParams(a.dp(26), -2);
            rkLp.rightMargin = a.dp(8);
            tile.addView(rankView, rkLp);

            final TextView nameView = a.text(title, 14f, TEXT_PRIMARY);
            nameView.setTypeface(null, Typeface.BOLD);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            nameView.setIncludeFontPadding(false);
            tile.addView(nameView, new LinearLayout.LayoutParams(0, -2, 1));

            final TextView chevron = a.text("›", 16f, TEXT_MUTED);
            chevron.setIncludeFontPadding(false);
            LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(-2, -2);
            chevLp.leftMargin = a.dp(8);
            tile.addView(chevron, chevLp);

            tile.setContentDescription("联想片名 " + title);
            tile.setOnClickListener(
                    v -> {
                        if (!current() || imeDraft.composing()) return;
                        imeDraft.clear();
                        keyboard.set(title);
                        changed();
                        submit(true);
                    });
            final FocusMotion.SpringHandle tileSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            tile,
                            1.024f,
                            p -> {
                                tileBg.setColor(
                                        FocusMotion.lerpColor(BG_HOT_CARD, TvV17Theme.FOCUS, p));
                                rankView.setTextColor(
                                        FocusMotion.lerpColor(rankIdleColor, 0xffb4690e, p));
                                nameView.setTextColor(
                                        FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                                chevron.setTextColor(
                                        FocusMotion.lerpColor(TEXT_MUTED, TEXT_ON_LIGHT, p));
                            });
            tile.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) userMovedRightPaneFocus = true;
                        tileSpring.setFocused(focused);
                    });
            if (rowStart) {
                tile.setOnKeyListener(
                        (v, keyCode, event) -> {
                            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                    && event.getAction() == KeyEvent.ACTION_DOWN) {
                                return restoreLeftFocus();
                            }
                            return false;
                        });
            }
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (rowStart) tLp.rightMargin = a.dp(10);
            row.addView(tile, tLp);
        }
        if (count % cols != 0 && row != null) {
            row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
        }

        Button directBtn =
                makeTvActionPill(
                        "直接搜索「" + trimmedQuery + "」",
                        "search-suggest-direct:" + trimmedQuery,
                        count == 0,
                        () -> {
                            if (!current() || imeDraft.composing()) return;
                            imeDraft.clear();
                            keyboard.set(trimmedQuery);
                            changed();
                            submit(true);
                        });
        directBtn.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        return restoreLeftFocus();
                    }
                    return false;
                });
        LinearLayout.LayoutParams dirLp = new LinearLayout.LayoutParams(-2, a.dp(36));
        dirLp.topMargin = a.dp(6);
        tvRecentContainer.addView(directBtn, dirLp);
    }

    private void showTvHistory() {
        if (tvRecentContainer == null) return;
        showingTvLiveSuggestions = false;
        if (tvResultRecycler != null) tvResultRecycler.setVisibility(View.GONE);
        if (tvStateContainer != null) tvStateContainer.setVisibility(View.GONE);
        if (tvFooterRow != null) tvFooterRow.setVisibility(View.GONE);
        syncFilterBarVisibility(false);
        if (tvRecentScroll != null) {
            tvRecentScroll.setVisibility(View.VISIBLE);
            tvRecentScroll.scrollTo(0, 0);
        }
        tvRecentContainer.removeAllViews();
        tvRecentContainer.setVisibility(View.VISIBLE);
        updateResultHeader();

        if (a.privateMode) {
            TextView priv = a.text("隐私模式已开启 · 不记录也不展示历史搜索词，仍可从下方热门推荐快速查找。", 13, TEXT_SECONDARY);
            priv.setLineSpacing(a.dp(4), 1f);
            LinearLayout.LayoutParams privLp = new LinearLayout.LayoutParams(-1, -2);
            privLp.bottomMargin = a.dp(12);
            tvRecentContainer.addView(priv, privLp);
        } else {
            List<String> history = history();
            if (!history.isEmpty()) {
                LinearLayout recentHead = a.row();
                recentHead.setGravity(Gravity.CENTER_VERTICAL);
                recentHead.setClipChildren(false);
                recentHead.setClipToPadding(false);
                TextView recTitle = a.text("最近搜索", 14.5f, TEXT_PRIMARY);
                recTitle.setTypeface(null, Typeface.BOLD);
                recTitle.setIncludeFontPadding(false);
                recentHead.addView(recTitle, new LinearLayout.LayoutParams(0, -2, 1));

                Button clearBtn =
                        makeTvActionPill(
                                "清除记录",
                                "search-clear-history",
                                false,
                                () -> {
                                    if (!current()) return;
                                    a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                                    showHistory();
                                    if (keyboard != null
                                            && TvSearchMatcher.isBlankQuery(keyboard.query())) {
                                        populateTvDefaultLeftSuggestions();
                                    }
                                });
                clearBtn.setTextSize(11.5f);
                clearBtn.setPadding(a.dp(12), 0, a.dp(12), 0);
                recentHead.addView(clearBtn, new LinearLayout.LayoutParams(-2, a.dp(30)));
                LinearLayout.LayoutParams rhLp = new LinearLayout.LayoutParams(-1, -2);
                rhLp.bottomMargin = a.dp(8);
                tvRecentContainer.addView(recentHead, rhLp);

                int perRow = columns >= 4 ? 4 : 3;
                LinearLayout chipRow = null;
                for (int i = 0; i < history.size(); i++) {
                    final String value = history.get(i);
                    final boolean isRowStart = (i % perRow == 0);
                    if (isRowStart) {
                        chipRow = a.row();
                        chipRow.setClipChildren(false);
                        chipRow.setClipToPadding(false);
                        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                        rLp.bottomMargin = a.dp(8);
                        tvRecentContainer.addView(chipRow, rLp);
                    }
                    final Button chip = new Button(a);
                    chip.setText(value);
                    chip.setTag("search-history:" + value);
                    chip.setAllCaps(false);
                    chip.setIncludeFontPadding(false);
                    chip.setStateListAnimator(null);
                    chip.setOutlineProvider(null);
                    chip.setSingleLine(true);
                    chip.setEllipsize(TextUtils.TruncateAt.END);
                    chip.setMaxWidth(a.dp(180));
                    chip.setMinWidth(a.dp(66));
                    chip.setMinimumWidth(a.dp(66));
                    chip.setMinHeight(0);
                    chip.setMinimumHeight(0);
                    chip.setTextSize(13f);
                    chip.setPadding(a.dp(15), 0, a.dp(15), 0);
                    final GradientDrawable bg = new GradientDrawable();
                    bg.setColor(BG_FILTER);
                    bg.setCornerRadius(a.dp(17));
                    chip.setBackground(bg);
                    chip.setTextColor(TEXT_PRIMARY);
                    UiCompat.setDefaultFocusHighlightEnabled(chip, false);
                    chip.setFocusable(true);
                    chip.setFocusableInTouchMode(true);
                    chip.setOnClickListener(
                            v -> {
                                if (!current()) return;
                                imeDraft.clear();
                                keyboard.set(value);
                                changed();
                                submit();
                            });
                    final FocusMotion.SpringHandle chipSpring =
                            FocusMotion.bindCustomSpring(
                                    a,
                                    chip,
                                    1.04f,
                                    p -> {
                                        bg.setColor(
                                                FocusMotion.lerpColor(
                                                        BG_FILTER, TvV17Theme.FOCUS, p));
                                        chip.setTextColor(
                                                FocusMotion.lerpColor(
                                                        TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                                    });
                    chip.setOnFocusChangeListener((v, focused) -> chipSpring.setFocused(focused));
                    if (isRowStart) {
                        chip.setOnKeyListener(
                                (v, keyCode, event) -> {
                                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                                        return restoreLeftFocus();
                                    }
                                    return false;
                                });
                    }
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-2, a.dp(34));
                    cLp.rightMargin = a.dp(9);
                    chipRow.addView(chip, cLp);
                }
            }
        }

        // Apple TV Trending / Hot Shows Discovery Grid (zero CMS source calls on blank search!)
        List<Cms.Video> hotList = collectTvHotRecommendations();
        if (!hotList.isEmpty()) {
            LinearLayout hotHead = a.row();
            hotHead.setGravity(Gravity.CENTER_VERTICAL);
            TextView hotTitle = a.text("热门推荐", 15f, TEXT_PRIMARY);
            hotTitle.setTypeface(null, Typeface.BOLD);
            hotTitle.setIncludeFontPadding(false);
            hotHead.addView(hotTitle, new LinearLayout.LayoutParams(-2, -2));
            TextView hotSub = a.text("  ·  热门剧集与电影，确认即搜", 11.5f, TEXT_MUTED);
            hotSub.setSingleLine(true);
            hotSub.setEllipsize(TextUtils.TruncateAt.END);
            hotSub.setIncludeFontPadding(false);
            hotHead.addView(hotSub, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams hhLp = new LinearLayout.LayoutParams(-1, -2);
            hhLp.topMargin = a.dp(8);
            hhLp.bottomMargin = a.dp(10);
            tvRecentContainer.addView(hotHead, hhLp);

            final int hotCols = 2;
            LinearLayout row = null;
            for (int i = 0; i < hotList.size(); i++) {
                final Cms.Video item = hotList.get(i);
                final String hotQuery = item.title.trim();
                final boolean rowStart = (i % hotCols == 0);
                if (rowStart) {
                    row = a.row();
                    row.setClipChildren(false);
                    row.setClipToPadding(false);
                    LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                    rl.bottomMargin = a.dp(9);
                    tvRecentContainer.addView(row, rl);
                }
                final LinearLayout tile = a.row();
                tile.setTag("search-hot:" + hotQuery);
                tile.setGravity(Gravity.CENTER_VERTICAL);
                tile.setPadding(a.dp(13), a.dp(10), a.dp(13), a.dp(10));
                tile.setFocusable(true);
                tile.setFocusableInTouchMode(true);
                tile.setClickable(true);
                UiCompat.setDefaultFocusHighlightEnabled(tile, false);
                final GradientDrawable tileBg = new GradientDrawable();
                tileBg.setColor(BG_HOT_CARD);
                tileBg.setCornerRadius(a.dp(13));
                tile.setBackground(tileBg);

                final int rankNum = i + 1;
                final int rankIdleColor = rankNum <= 3 ? 0xfff5c16c : TEXT_MUTED;
                final TextView rankView =
                        a.text(String.format(Locale.ROOT, "%02d", rankNum), 14f, rankIdleColor);
                rankView.setTypeface(null, Typeface.BOLD);
                rankView.setIncludeFontPadding(false);
                LinearLayout.LayoutParams rkLp = new LinearLayout.LayoutParams(a.dp(28), -2);
                rkLp.rightMargin = a.dp(8);
                tile.addView(rankView, rkLp);

                LinearLayout textCol = a.vertical();
                final TextView nameView = a.text(hotQuery, 13.5f, TEXT_PRIMARY);
                nameView.setTypeface(null, Typeface.BOLD);
                nameView.setSingleLine(true);
                nameView.setEllipsize(TextUtils.TruncateAt.END);
                nameView.setIncludeFontPadding(false);
                textCol.addView(nameView, new LinearLayout.LayoutParams(-1, -2));

                StringBuilder metaSb = new StringBuilder();
                if (item.year != null && !item.year.trim().isEmpty()) {
                    metaSb.append(item.year.trim());
                }
                if (item.genre != null && !item.genre.trim().isEmpty()) {
                    if (metaSb.length() > 0) metaSb.append(" · ");
                    metaSb.append(item.genre.trim());
                }
                if (item.doubanScore != null && !item.doubanScore.trim().isEmpty()) {
                    if (metaSb.length() > 0) metaSb.append(" · ");
                    metaSb.append("豆 ").append(item.doubanScore.trim());
                }
                final TextView subView =
                        a.text(metaSb.length() > 0 ? metaSb.toString() : "热门推荐", 11f, TEXT_MUTED);
                subView.setSingleLine(true);
                subView.setEllipsize(TextUtils.TruncateAt.END);
                subView.setIncludeFontPadding(false);
                LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
                subLp.topMargin = a.dp(3);
                textCol.addView(subView, subLp);
                tile.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1));

                final TextView chevron = a.text("›", 16f, TEXT_MUTED);
                chevron.setIncludeFontPadding(false);
                LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(-2, -2);
                chevLp.leftMargin = a.dp(8);
                tile.addView(chevron, chevLp);

                tile.setContentDescription(hotQuery + " " + subView.getText());
                tile.setOnClickListener(
                        v -> {
                            if (!current()) return;
                            imeDraft.clear();
                            keyboard.set(hotQuery);
                            changed();
                            submit();
                        });
                final FocusMotion.SpringHandle tileSpring =
                        FocusMotion.bindCustomSpring(
                                a,
                                tile,
                                1.026f,
                                p -> {
                                    tileBg.setColor(
                                            FocusMotion.lerpColor(
                                                    BG_HOT_CARD, TvV17Theme.FOCUS, p));
                                    rankView.setTextColor(
                                            FocusMotion.lerpColor(rankIdleColor, 0xffb4690e, p));
                                    nameView.setTextColor(
                                            FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                                    subView.setTextColor(
                                            FocusMotion.lerpColor(TEXT_MUTED, 0xff465568, p));
                                    chevron.setTextColor(
                                            FocusMotion.lerpColor(TEXT_MUTED, TEXT_ON_LIGHT, p));
                                });
                tile.setOnFocusChangeListener((v, focused) -> tileSpring.setFocused(focused));
                if (rowStart) {
                    tile.setOnKeyListener(
                            (v, keyCode, event) -> {
                                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                        && event.getAction() == KeyEvent.ACTION_DOWN) {
                                    return restoreLeftFocus();
                                }
                                return false;
                            });
                }
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (rowStart) tLp.rightMargin = a.dp(10);
                row.addView(tile, tLp);
            }
            if (hotList.size() % hotCols != 0 && row != null) {
                row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
            }
        }
    }

    List<String> history() {
        List<String> out = new ArrayList<>();
        if (!current() || a.privateMode) return out;
        try {
            JSONArray list = new JSONArray(a.prefs.getString(Prefs.GLOBAL_SEARCH_HISTORY, "[]"));
            for (int i = 0; i < Math.min(8, list.length()); i++) {
                String text = list.optString(i);
                if (!text.isEmpty()) out.add(text);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    void saveHistory(String query) {
        if (!current() || a.privateMode || TvSearchMatcher.isBlankQuery(query)) return;
        query = query.trim();
        List<String> previous = history();
        previous.remove(query);
        previous.add(0, query);
        JSONArray list = new JSONArray();
        for (int i = 0; i < Math.min(8, previous.size()); i++) list.put(previous.get(i));
        a.prefs.edit().putString(Prefs.GLOBAL_SEARCH_HISTORY, list.toString()).apply();
    }

    private View buildTvSearchGlyph() {
        View glyph =
                new View(a) {
                    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

                    @Override
                    protected void onDraw(Canvas canvas) {
                        super.onDraw(canvas);
                        int w = getWidth();
                        int h = getHeight();
                        if (w <= 0 || h <= 0) return;
                        float s = Math.min(w, h) * 0.62f;
                        float cx = w * 0.48f;
                        float cy = h * 0.45f;
                        float r = s * 0.36f;
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(Math.max(1.8f, s * 0.12f));
                        p.setStrokeCap(Paint.Cap.ROUND);
                        p.setColor(
                                FocusMotion.lerpColor(
                                        TEXT_MUTED, TEXT_PRIMARY, tvSearchGlyphFocusProgress));
                        canvas.drawCircle(cx, cy, r, p);
                        float d = r * 0.72f;
                        canvas.drawLine(cx + d, cy + d, cx + r * 1.42f, cy + r * 1.42f, p);
                    }
                };
        glyph.setFocusable(false);
        glyph.setClickable(false);
        return glyph;
    }

    private View buildTvVoiceIconButton() {
        final float[] voiceFocusProgress = {0f};
        final View iconBtn =
                new View(a) {
                    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    private final RectF oval = new RectF();

                    @Override
                    protected void onDraw(Canvas canvas) {
                        super.onDraw(canvas);
                        int w = getWidth();
                        int h = getHeight();
                        if (w <= 0 || h <= 0) return;
                        int tint =
                                FocusMotion.lerpColor(
                                        0xffe6edf7, TEXT_ON_LIGHT, voiceFocusProgress[0]);
                        float s = Math.min(w, h) * 0.54f;
                        float cx = w * 0.5f;
                        float cy = h * 0.44f;
                        float sw = Math.max(1.8f, s * 0.11f);

                        fillPaint.setStyle(Paint.Style.FILL);
                        fillPaint.setColor(tint);
                        strokePaint.setStyle(Paint.Style.STROKE);
                        strokePaint.setStrokeWidth(sw);
                        strokePaint.setStrokeCap(Paint.Cap.ROUND);
                        strokePaint.setColor(tint);

                        // Microphone capsule
                        float capW = s * 0.34f;
                        float capH = s * 0.54f;
                        oval.set(
                                cx - capW * 0.5f,
                                cy - capH * 0.58f,
                                cx + capW * 0.5f,
                                cy + capH * 0.42f);
                        canvas.drawRoundRect(oval, capW * 0.5f, capW * 0.5f, fillPaint);

                        // Pickup cradle arc
                        float arcR = s * 0.33f;
                        oval.set(cx - arcR, cy - arcR * 0.65f, cx + arcR, cy + arcR * 1.15f);
                        canvas.drawArc(oval, 15f, 150f, false, strokePaint);

                        // Stand stem and base
                        float stemTop = cy + arcR * 1.15f;
                        float stemBottom = stemTop + s * 0.22f;
                        canvas.drawLine(cx, stemTop, cx, stemBottom, strokePaint);
                        canvas.drawLine(
                                cx - s * 0.22f,
                                stemBottom,
                                cx + s * 0.22f,
                                stemBottom,
                                strokePaint);
                    }
                };
        iconBtn.setTag("search-voice-button");
        iconBtn.setContentDescription("语音搜索");
        iconBtn.setFocusable(true);
        iconBtn.setFocusableInTouchMode(true);
        iconBtn.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(iconBtn, false);
        final GradientDrawable voiceBg = new GradientDrawable();
        voiceBg.setColor(BG_KEY);
        voiceBg.setCornerRadius(a.dp(8));
        iconBtn.setBackground(voiceBg);
        iconBtn.setOnClickListener(v -> triggerVoiceSearch());
        final FocusMotion.SpringHandle voiceSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        iconBtn,
                        1.05f,
                        p -> {
                            voiceFocusProgress[0] = p;
                            voiceBg.setColor(FocusMotion.lerpColor(BG_KEY, TvV17Theme.FOCUS, p));
                            iconBtn.invalidate();
                        });
        iconBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) lastLeftFocusTag = "search-voice-button";
                    voiceSpring.setFocused(focused);
                });
        iconBtn.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (input != null && input.isShown() && input.isFocusable()) {
                            return input.requestFocus();
                        }
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (tvQrIconBtn != null
                                && tvQrIconBtn.isShown()
                                && tvQrIconBtn.isFocusable()) {
                            return tvQrIconBtn.requestFocus();
                        }
                        return focusRightFromLeft();
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        return true;
                    }
                    return false;
                });
        return iconBtn;
    }

    private View buildTvQrIconButton() {
        final float[] qrFocusProgress = {0f};
        final View iconBtn =
                new View(a) {
                    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    private final RectF box = new RectF();

                    @Override
                    protected void onDraw(Canvas canvas) {
                        super.onDraw(canvas);
                        int w = getWidth();
                        int h = getHeight();
                        if (w <= 0 || h <= 0) return;
                        int tint =
                                FocusMotion.lerpColor(
                                        0xffe6edf7, TEXT_ON_LIGHT, qrFocusProgress[0]);
                        float s = Math.min(w, h) * 0.56f;
                        float ox = (w - s) * 0.5f;
                        float oy = (h - s) * 0.5f;
                        float unit = s / 7f;
                        float sw = Math.max(1.5f, unit * 0.62f);
                        float cr = unit * 0.35f;

                        strokePaint.setStyle(Paint.Style.STROKE);
                        strokePaint.setStrokeWidth(sw);
                        strokePaint.setColor(tint);
                        fillPaint.setStyle(Paint.Style.FILL);
                        fillPaint.setColor(tint);

                        drawFinder(canvas, ox, oy, unit * 3f, cr);
                        drawFinder(canvas, ox + unit * 4f, oy, unit * 3f, cr);
                        drawFinder(canvas, ox, oy + unit * 4f, unit * 3f, cr);

                        drawDot(canvas, ox + unit * 4.0f, oy + unit * 4.0f, unit * 1.1f);
                        drawDot(canvas, ox + unit * 5.9f, oy + unit * 4.0f, unit * 1.1f);
                        drawDot(canvas, ox + unit * 4.95f, oy + unit * 4.95f, unit * 1.1f);
                        drawDot(canvas, ox + unit * 4.0f, oy + unit * 5.9f, unit * 1.1f);
                        drawDot(canvas, ox + unit * 5.9f, oy + unit * 5.9f, unit * 1.1f);
                    }

                    private void drawFinder(
                            Canvas canvas, float x, float y, float size, float radius) {
                        float inset = strokePaint.getStrokeWidth() * 0.5f;
                        box.set(x + inset, y + inset, x + size - inset, y + size - inset);
                        canvas.drawRoundRect(box, radius, radius, strokePaint);
                        float pip = size * 0.34f;
                        float px = x + (size - pip) * 0.5f;
                        float py = y + (size - pip) * 0.5f;
                        box.set(px, py, px + pip, py + pip);
                        canvas.drawRoundRect(box, radius * 0.5f, radius * 0.5f, fillPaint);
                    }

                    private void drawDot(Canvas canvas, float x, float y, float size) {
                        box.set(x, y, x + size, y + size);
                        canvas.drawRoundRect(box, size * 0.25f, size * 0.25f, fillPaint);
                    }
                };
        iconBtn.setTag("search-qr-button");
        iconBtn.setContentDescription("手机扫码输入");
        iconBtn.setFocusable(true);
        iconBtn.setFocusableInTouchMode(true);
        iconBtn.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(iconBtn, false);
        final GradientDrawable qrBg = new GradientDrawable();
        qrBg.setColor(BG_KEY);
        qrBg.setCornerRadius(a.dp(8));
        iconBtn.setBackground(qrBg);
        iconBtn.setOnClickListener(
                v -> {
                    try {
                        String address = ensureQrServer(false);
                        TvQrInputHelper.showSearchBubble(a, v, address);
                    } catch (Exception error) {
                        a.toast("未检测到局域网连接，请确认电视已连接 Wi-Fi 或有线网络");
                    }
                });
        final FocusMotion.SpringHandle qrSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        iconBtn,
                        1.05f,
                        p -> {
                            qrFocusProgress[0] = p;
                            qrBg.setColor(FocusMotion.lerpColor(BG_KEY, TvV17Theme.FOCUS, p));
                            iconBtn.invalidate();
                        });
        iconBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) lastLeftFocusTag = "search-qr-button";
                    qrSpring.setFocused(focused);
                });
        iconBtn.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (tvVoiceIconBtn != null
                                && tvVoiceIconBtn.isShown()
                                && tvVoiceIconBtn.isFocusable()) {
                            return tvVoiceIconBtn.requestFocus();
                        }
                        if (input != null && input.isShown() && input.isFocusable()) {
                            return input.requestFocus();
                        }
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        return focusRightFromLeft();
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        return true;
                    }
                    return false;
                });
        return iconBtn;
    }

    /**
     * Suspends background search/QR activity when pushing a child Detail screen above Search on TV
     * while keeping {@code retainedRoot} attached in {@code tvStage} for fast BACK resume.
     */
    void pauseForChildPage() {
        if (splitMotion != null) finishPaneMotion();
        hideCollapseReminderBubble(false);
        cancelSuggestions();
        if (imeActive && keyboard != null && contextMatches()) {
            readImeDraft();
            imeDraft.close(keyboard);
        }
        imeActive = false;
        imeSoftInputConfirmed = false;
        imeNudgePosted = false;
        if (pendingImeRead != null) {
            a.ui.removeCallbacks(pendingImeRead);
            pendingImeRead = null;
        }
        closed = true;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
        }
        qrDialog = null;
        TvQrInputHelper.dismissActive();
        closeQrServer();
        rememberSourcePosition();
        if (resultScroll != null) savedResultScroll = resultScroll.getScrollY();
        if (pendingInputClick != null) {
            a.ui.removeCallbacks(pendingInputClick);
            pendingInputClick = null;
        }
        hideSystemIme();
        if (pendingSearch != null) {
            a.ui.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        boolean hadPendingRender = pendingRender != null;
        searchSerial++;
        cancelWork();
        boolean unrendered = hasUnrenderedResults();
        resumeSyncNeeded = hadPendingRender || unrendered;
        resumeResultsSyncNeeded = hadPendingRender || unrendered;
        if (!shouldCacheSearchSnapshot(
                contextMatches(),
                a.privateMode,
                submitted,
                results.size(),
                searchSites.size(),
                finished,
                matched,
                busy)) {
            cache = null;
            return;
        }
        cacheResults();
    }

    /**
     * Releases reconstructable off-screen artwork and cancels stale in-flight poster loads while
     * Search is occluded in the back stack, keeping query, results, focus, and scroll intact.
     */
    void trimOccludedMemory(int level) {
        if (searchArtworkScope != 0) {
            ImageLoader.cancelScope(a, searchArtworkScope);
            searchArtworkScope = ImageLoader.newScope();
        }
        if (tvResultRecycler != null
                && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            try {
                tvResultRecycler.getRecycledViewPool().clear();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void close() {
        if (splitMotion != null) finishPaneMotion();
        hideCollapseReminderBubble(false);
        tvCollapseBubble = null;
        retainedRoot = null;
        retainedBody = null;
        resumeSyncNeeded = false;
        resumeResultsSyncNeeded = false;
        cancelSuggestions();
        if (imeActive && keyboard != null && contextMatches()) {
            readImeDraft();
            imeDraft.close(keyboard);
        }
        imeActive = false;
        imeSoftInputConfirmed = false;
        imeNudgePosted = false;
        if (pendingImeRead != null) {
            a.ui.removeCallbacks(pendingImeRead);
            pendingImeRead = null;
        }
        closed = true;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
        }
        qrDialog = null;
        TvQrInputHelper.dismissActive();
        closeQrServer();
        rememberSourcePosition();
        if (resultScroll != null) savedResultScroll = resultScroll.getScrollY();
        if (pendingInputClick != null) {
            a.ui.removeCallbacks(pendingInputClick);
            pendingInputClick = null;
        }
        hideSystemIme();
        if (pendingSearch != null) {
            a.ui.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        clearCards();
        searchSerial++;
        cancelWork();
        if (contextMatches()
                && !submitted.isEmpty()
                && resultConfig == a.config
                && resultPrivateMode == a.privateMode) {
            for (Cms.Site site : searchSites)
                if (!results.containsKey(site.key)) {
                    results.put(
                            site.key,
                            new SourceResult(
                                    site, Collections.emptyList(), SearchCoordinator.Outcome.BUSY));
                    finished++;
                    busy++;
                }
        }
        cacheResults();
        if (a.marcoRemote != null) a.marcoRemote.onScreenChanged();
    }
}
