package com.cloud.movie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/**
 * Multi-platform detail rating badges (豆瓣 / TMDB / MDBList / 烂番茄) with custom vector mini-icon
 * emblems, website-managed display preferences,
 * and a rich multi-platform rating breakdown sheet.
 */
final class MobileRatingBadges {
    static final int KIND_DOUBAN = 1;
    static final int KIND_TMDB = 2;
    static final int KIND_MDBLIST = 3;
    static final int KIND_RT_FRESH = 4;
    static final int KIND_RT_ROTTEN = 5;
    static final int KIND_IMDB = 6;

    static final class State {
        boolean hideSetup;
        double doubanScore;
        double tmdbScore;
        int mdblistScore;
        int rtPercent;
        int rtAudience;
        int metacritic;
        double imdbScore;
        double traktScore;
        TmdbService.EnrichedMeta tmdbMeta;
        boolean doubanSettled;
        boolean tmdbSettled;
        boolean mdblistSettled;
        int request;
        int lookupId;
        boolean lookupTv;
        boolean refreshMissing;
        boolean listTmdb;
        boolean listRt;
        MobileWebsiteMetadata profile;
        Runnable updateSheet;
        Cms.Video sheetVideo;
        MobileBottomSheet.SheetHandle sheet;

        void begin(MobileWebsiteMetadata next) {
            request++;
            refreshMissing = false;
            profile = next;
            lookupId = 0;
            tmdbScore = imdbScore = traktScore = 0;
            tmdbMeta = null;
            mdblistScore = rtAudience = metacritic = 0;
            if (listRt) rtPercent = 0;
            listRt = listTmdb = false;
            tmdbSettled = next.tmdbKey.isEmpty();
            mdblistSettled = next.listKey.isEmpty();
        }

        void matched(int id, boolean tv, double vote) {
            lookupId = id;
            lookupTv = tv;
            if (vote > 0 && vote <= 10) {
                tmdbScore = vote;
                listTmdb = false;
            }
        }

        void accept(TrackingRatingService.MultiRating result) {
            mdblistScore = result.mdblistScore;
            if (result.rottenTomatoes > 0) {
                rtPercent = result.rottenTomatoes;
                listRt = true;
            }
            rtAudience = result.rtAudience;
            metacritic = result.metacritic;
            imdbScore = result.imdb;
            traktScore = result.trakt;
            if (result.tmdb > 0 && tmdbScore <= 0) {
                tmdbScore = result.tmdb;
                listTmdb = true;
            }
            mdblistSettled = true;
        }

        boolean retryable() {
            if (profile == null || !tmdbSettled || !mdblistSettled) return false;
            boolean missingTmdb =
                    profile.tmdb
                            && tmdbScore <= 0
                            && (!profile.tmdbKey.isEmpty() || !profile.listKey.isEmpty());
            boolean missingList =
                    (profile.list && mdblistScore == 0) || (profile.rotten && rtPercent <= 0);
            return missingTmdb || (!profile.listKey.isEmpty() && missingList);
        }

        void resetForVideo() {
            doubanScore = 0.0;
            tmdbScore = 0.0;
            mdblistScore = 0;
            rtPercent = -1;
            rtAudience = 0;
            metacritic = 0;
            imdbScore = 0.0;
            traktScore = 0.0;
            tmdbMeta = null;
            doubanSettled = false;
            tmdbSettled = false;
            mdblistSettled = false;
        }

        Scores effectiveScores(Cms.Video video, boolean showDouban, boolean showRt) {
            boolean needDb = showDouban && !(doubanScore >= 2.0 && doubanScore <= 9.9);
            boolean needRt = showRt && !(rtPercent >= 1 && rtPercent <= 100);
            // One snapshot for this render only. A later render must see any new metadata.
            ImmersivePoster.Ratings local =
                    needDb || needRt ? ImmersivePoster.extractImmediateRatings(video) : null;
            return new Scores(
                    needDb ? local.douban : doubanScore, needRt ? local.rtPercent : rtPercent);
        }
    }

    static final class Scores {
        final double douban;
        final int rtPercent;

        Scores(double db, int rt) {
            douban = db >= 2.0 && db <= 9.9 ? db : 0.0;
            rtPercent = rt >= 1 && rt <= 100 ? rt : -1;
        }
    }

    private MobileRatingBadges() {}

    static boolean isDoubanEnabled(MainActivity a) {
        MobileWebsiteMetadata w = TmdbService.website(a);
        return w.douban;
    }

    static boolean isTmdbEnabled(MainActivity a) {
        MobileWebsiteMetadata w = TmdbService.website(a);
        return w.tmdb;
    }

    static boolean isMdblistEnabled(MainActivity a) {
        MobileWebsiteMetadata w = TmdbService.website(a);
        return w.list;
    }

    static boolean isRtEnabled(MainActivity a) {
        MobileWebsiteMetadata w = TmdbService.website(a);
        return w.rotten;
    }

    static int enabledCount(MainActivity a) {
        int c = 0;
        if (isDoubanEnabled(a)) c++;
        if (isTmdbEnabled(a)) c++;
        if (isMdblistEnabled(a)) c++;
        if (isRtEnabled(a)) c++;
        return c;
    }

    static String settingsSummary(MainActivity a) {
        int n = enabledCount(a);
        if (n == 0) return "已全部隐藏";
        if (n == 4) return "已开启 4 项";
        StringBuilder sb = new StringBuilder();
        if (isDoubanEnabled(a)) sb.append("豆瓣");
        if (isTmdbEnabled(a)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("TMDB");
        }
        if (isMdblistEnabled(a)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("MDBList");
        }
        if (isRtEnabled(a)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("烂番茄");
        }
        return sb.toString();
    }

    static boolean hasTmdbKey(MainActivity a) {
        MobileWebsiteMetadata w = TmdbService.website(a);
        return !w.tmdbKey.isEmpty();
    }

    static boolean isTmdbConfigured(MainActivity a) {
        return TmdbService.isConfigured(a);
    }

    static String formatDoubanScore(double score) {
        return (score >= 2.0 && score <= 9.9) ? String.format(Locale.US, "豆瓣 %.1f", score) : "";
    }

    static String formatTmdbScore(double score) {
        return (score > 0.0 && score <= 10.0) ? String.format(Locale.US, "TMDB %.1f", score) : "";
    }

    static String formatMdblistScore(int score) {
        return (score >= 1 && score <= 100) ? ("MDBList " + score) : "";
    }

    static String formatRtScore(int pct) {
        return (pct >= 1 && pct <= 100) ? ("烂番茄 " + pct + "%") : "";
    }

    static String formatCompactDoubanScore(double score) {
        return (score >= 2.0 && score <= 9.9) ? String.format(Locale.US, "%.1f", score) : "";
    }

    static String formatCompactTmdbScore(double score) {
        return (score > 0.0 && score <= 10.0) ? String.format(Locale.US, "%.1f", score) : "";
    }

    static String formatCompactMdblistScore(int score) {
        return (score >= 1 && score <= 100) ? String.valueOf(score) : "";
    }

    static String formatCompactRtScore(int pct) {
        return (pct >= 1 && pct <= 100) ? (pct + "%") : "";
    }

    static String formatCompactImdbScore(double score) {
        return (score > 0.0 && score <= 10.0) ? String.format(Locale.US, "%.1f", score) : "";
    }

    /**
     * Renders the enabled borderless rating emblems (icon + numeric score, zero frame/box) into
     * {@code host}.
     */
    static void renderDetailBar(
            final MainActivity a,
            final LinearLayout host,
            final Cms.Video video,
            final State state,
            final Runnable onOpenTmdbApi,
            final Runnable onOpenMdblistApi,
            final Runnable onSettingsChanged) {
        if (a == null || host == null) return;
        host.removeAllViews();
        final State st = state != null ? state : new State();
        final MobileTheme.Palette p = MobileTheme.of(a);
        if (st.sheet != null) {
            if (st.sheet.isActive() && video == st.sheetVideo) {
                st.updateSheet.run();
            } else {
                if (st.sheet.isActive()) st.sheet.dismiss();
                st.sheet = null;
                st.updateSheet = null;
                st.sheetVideo = null;
            }
        }
        final String displayTitle =
                video != null && video.title != null ? video.title.trim() : "影片评分";

        final Runnable openBreakdown =
                () ->
                        showRatingBreakdownSheet(
                                a,
                                displayTitle,
                                video,
                                st,
                                onOpenTmdbApi,
                                onOpenMdblistApi,
                                onSettingsChanged);

        // 1. 豆瓣评分 (Keyless, borderless custom icon + numeric score)
        boolean showDouban = isDoubanEnabled(a);
        boolean showRt = isRtEnabled(a);
        Scores scores = st.effectiveScores(video, showDouban, showRt);
        if (showDouban) {
            double db = scores.douban;
            if (db >= 2.0 && db <= 9.9) {
                View badge =
                        createBadgePill(
                                a,
                                p,
                                KIND_DOUBAN,
                                formatCompactDoubanScore(db),
                                false,
                                openBreakdown);
                badge.setTag("detail-douban-rating");
                badge.setContentDescription(formatDoubanScore(db));
                addBadgeWithGap(a, host, badge);
            }
        }

        // 2. TMDB 评分 (Requires TMDB API Key, or backfilled via MDBList API)
        if (isTmdbEnabled(a)) {
            if (st.tmdbScore > 0.0 && st.tmdbScore <= 10.0) {
                View badge =
                        createBadgePill(
                                a,
                                p,
                                KIND_TMDB,
                                formatCompactTmdbScore(st.tmdbScore),
                                false,
                                openBreakdown);
                badge.setTag("detail-tmdb-rating");
                badge.setContentDescription(formatTmdbScore(st.tmdbScore));
                addBadgeWithGap(a, host, badge);
            } else if (!st.hideSetup
                    && !isTmdbConfigured(a)
                    && !TrackingRatingService.hasMdblistKey(a)) {
                View guide =
                        createBadgePill(
                                a,
                                p,
                                KIND_TMDB,
                                "TMDB·网站",
                                true,
                                () -> {
                                    if (onOpenTmdbApi != null) onOpenTmdbApi.run();
                                });
                guide.setTag("detail-tmdb-config-guide");
                addBadgeWithGap(a, host, guide);
            }
        }

        // 3. IMDb 评分 (Auto-surfaced inline when MDBList returns IMDb score)
        if (isMdblistEnabled(a) && st.imdbScore > 0.0 && st.imdbScore <= 10.0) {
            View badge =
                    createBadgePill(
                            a,
                            p,
                            KIND_IMDB,
                            formatCompactImdbScore(st.imdbScore),
                            false,
                            openBreakdown);
            badge.setTag("detail-imdb-rating");
            badge.setContentDescription(String.format(Locale.US, "IMDb %.1f", st.imdbScore));
            addBadgeWithGap(a, host, badge);
        }

        // 4. MDBList 评分 (Requires free MDBList API Key)
        if (isMdblistEnabled(a)) {
            if (st.mdblistScore >= 1 && st.mdblistScore <= 100) {
                View badge =
                        createBadgePill(
                                a,
                                p,
                                KIND_MDBLIST,
                                formatCompactMdblistScore(st.mdblistScore),
                                false,
                                openBreakdown);
                badge.setTag("detail-mdblist-rating");
                badge.setContentDescription(formatMdblistScore(st.mdblistScore));
                addBadgeWithGap(a, host, badge);
            } else if (!st.hideSetup && !TrackingRatingService.hasMdblistKey(a)) {
                View guide =
                        createBadgePill(
                                a,
                                p,
                                KIND_MDBLIST,
                                "MDB·配置",
                                true,
                                () -> {
                                    if (onOpenMdblistApi != null) onOpenMdblistApi.run();
                                });
                guide.setTag("detail-mdblist-config-guide");
                addBadgeWithGap(a, host, guide);
            }
        }

        // 5. 烂番茄指数 (Keyless best-effort + official boost via MDBList API)
        if (showRt) {
            int rt = scores.rtPercent;
            if (rt >= 1 && rt <= 100) {
                int rtKind = rt >= 60 ? KIND_RT_FRESH : KIND_RT_ROTTEN;
                View badge =
                        createBadgePill(
                                a, p, rtKind, formatCompactRtScore(rt), false, openBreakdown);
                badge.setTag("detail-rt-rating");
                badge.setContentDescription(formatRtScore(rt));
                addBadgeWithGap(a, host, badge);
            } else if (!st.hideSetup && !TrackingRatingService.hasMdblistKey(a)) {
                View guide =
                        createBadgePill(
                                a,
                                p,
                                KIND_RT_FRESH,
                                "烂番茄·配置",
                                true,
                                () -> {
                                    if (onOpenMdblistApi != null) onOpenMdblistApi.run();
                                });
                guide.setTag("detail-rt-config-guide");
                addBadgeWithGap(a, host, guide);
            }
        }
        if (st.retryable() && onSettingsChanged != null) {
            TextView retry = a.text("重试评分", 12f, p.accent);
            retry.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(6));
            retry.setTag("detail-retry-ratings");
            retry.setOnClickListener(v -> onSettingsChanged.run());
            addBadgeWithGap(a, host, retry);
        }
    }

    private static void addBadgeWithGap(MainActivity a, LinearLayout host, View badge) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = a.dp(14);
        host.addView(badge, lp);
    }

    /**
     * Creates one borderless inline rating item: original custom vector emblem + clean bold score
     * directly on the detail surface (zero box border, zero pill fill).
     */
    static LinearLayout createBadgePill(
            MainActivity a,
            MobileTheme.Palette p,
            int kind,
            String label,
            boolean isGuidePill,
            Runnable onClick) {
        LinearLayout item = a.row();
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(a.dp(1), a.dp(4), a.dp(1), a.dp(4));
        item.setBackground(null);

        int iconSizeDp = isGuidePill ? 16 : 18;
        BadgeIconView icon = new BadgeIconView(a, kind);
        if (isGuidePill) {
            icon.setAlpha(0.74f);
        }
        LinearLayout.LayoutParams icLp =
                new LinearLayout.LayoutParams(a.dp(iconSizeDp), a.dp(iconSizeDp));
        icLp.rightMargin = a.dp(5);
        item.addView(icon, icLp);

        int inkColor = isGuidePill ? p.textSecondary : p.textPrimary;
        TextView tv = a.text(label, isGuidePill ? 11.5f : 13.5f, inkColor);
        tv.setTypeface(null, isGuidePill ? Typeface.NORMAL : Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        item.addView(tv);

        if (isGuidePill) {
            MobileIcons.IconView chevron =
                    MobileIcons.create(a, MobileIcons.IC_CHEVRON_RIGHT, 10f, p.textTertiary);
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(a.dp(10), a.dp(10));
            chLp.leftMargin = a.dp(2);
            item.addView(chevron, chLp);
        }

        if (onClick != null) {
            MobileMotion.bindPress(item, 0.94f);
            item.setOnClickListener(v -> onClick.run());
        }
        return item;
    }

    private static int brandTintForKind(int kind) {
        switch (kind) {
            case KIND_DOUBAN:
                return 0xFF10B981;
            case KIND_TMDB:
                return 0xFF06B6D4;
            case KIND_MDBLIST:
                return 0xFF6366F1;
            case KIND_IMDB:
                return 0xFFF59E0B;
            case KIND_RT_ROTTEN:
                return 0xFF65A30D;
            case KIND_RT_FRESH:
            default:
                return 0xFFF43F5E;
        }
    }

    private static int textColorForKind(int kind, boolean dark) {
        switch (kind) {
            case KIND_DOUBAN:
                return dark ? 0xFF34D399 : 0xFF047857;
            case KIND_TMDB:
                return dark ? 0xFF38BDF8 : 0xFF0369A1;
            case KIND_MDBLIST:
                return dark ? 0xFFA5B4FC : 0xFF4338CA;
            case KIND_IMDB:
                return dark ? 0xFFFCD34D : 0xFFB45309;
            case KIND_RT_ROTTEN:
                return dark ? 0xFFBEF264 : 0xFF4D7C0F;
            case KIND_RT_FRESH:
            default:
                return dark ? 0xFFFDA4AF : 0xFFE11D48;
        }
    }

    // =========================================================================
    // Multi-Platform Rating Breakdown Bottom Sheet (Tap any populated badge)
    // =========================================================================

    static void showRatingBreakdownSheet(
            final MainActivity a,
            final String title,
            final Cms.Video video,
            final State st,
            final Runnable onOpenTmdbApi,
            final Runnable onOpenMdblistApi,
            final Runnable onSettingsChanged) {
        if (a == null || a.isFinishing()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] hRef = new MobileBottomSheet.SheetHandle[1];

        LinearLayout body = a.vertical();
        body.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(8));

        st.sheetVideo = video;
        st.updateSheet =
                () ->
                        fillBreakdown(
                                a,
                                p,
                                body,
                                hRef,
                                video,
                                st,
                                onOpenTmdbApi,
                                onOpenMdblistApi,
                                onSettingsChanged);
        st.updateSheet.run();
        st.sheet =
                hRef[0] =
                        MobileBottomSheet.showHandle(
                                a,
                                title.isEmpty() ? "多平台评分" : title,
                                "多平台评分明细",
                                null,
                                null,
                                body,
                                true);
    }

    private static void fillBreakdown(
            MainActivity a,
            MobileTheme.Palette p,
            LinearLayout body,
            MobileBottomSheet.SheetHandle[] hRef,
            Cms.Video video,
            State st,
            Runnable onOpenTmdbApi,
            Runnable onOpenMdblistApi,
            Runnable onSettingsChanged) {
        body.removeAllViews();
        Scores scores = st.effectiveScores(video, true, true);
        double db = scores.douban;
        int rt = scores.rtPercent;

        // 4 primary score cards
        if (isDoubanEnabled(a))
            addScoreDetailRow(
                    a,
                    p,
                    body,
                    KIND_DOUBAN,
                    "豆瓣评分",
                    db >= 2.0 ? String.format(Locale.US, "%.1f 分", db) : "暂未匹配",
                    "免登录免配置 · 自动抓取豆瓣公开评分",
                    null,
                    null);
        if (isTmdbEnabled(a))
            addScoreDetailRow(
                    a,
                    p,
                    body,
                    KIND_TMDB,
                    "TMDB 评分",
                    st.tmdbScore > 0
                            ? String.format(Locale.US, "%.1f 分", st.tmdbScore)
                            : !st.tmdbSettled || !st.mdblistSettled ? "获取中" : "暂无评分",
                    st.listTmdb
                            ? "由 MDBList 提供"
                            : isTmdbConfigured(a)
                                    ? (st.tmdbMeta != null && !st.tmdbMeta.genres.isEmpty()
                                            ? st.tmdbMeta.genres
                                            : "TMDB 用户评分（满分 10）")
                                    : "网站管理员配置 TMDB 后可获取评分和分集简介",
                    isTmdbConfigured(a) ? null : "查看设置",
                    () -> {
                        if (hRef[0] != null) hRef[0].dismiss();
                        if (onOpenTmdbApi != null) onOpenTmdbApi.run();
                    });
        if (isMdblistEnabled(a))
            addScoreDetailRow(
                    a,
                    p,
                    body,
                    KIND_MDBLIST,
                    "MDBList 评分",
                    st.mdblistScore > 0
                            ? (st.mdblistScore + " / 100")
                            : st.mdblistSettled ? "暂无评分" : "获取中",
                    TrackingRatingService.hasMdblistKey(a)
                            ? "综合多平台加权指数（满分 100）"
                            : "MDBList 由网站管理员统一配置",
                    TrackingRatingService.hasMdblistKey(a) ? null : "查看设置",
                    () -> {
                        if (hRef[0] != null) hRef[0].dismiss();
                        if (onOpenMdblistApi != null) onOpenMdblistApi.run();
                    });
        if (isRtEnabled(a))
            addScoreDetailRow(
                    a,
                    p,
                    body,
                    rt > 0 && rt < 60 ? KIND_RT_ROTTEN : KIND_RT_FRESH,
                    "烂番茄指数",
                    rt > 0
                            ? (rt + "% " + (rt >= 60 ? "新鲜" : "烂"))
                            : st.mdblistSettled ? "暂无评分" : "获取中",
                    TrackingRatingService.hasMdblistKey(a)
                            ? (st.rtAudience > 0
                                    ? ("影评人新鲜度 · 观众爆米花 " + st.rtAudience + "%")
                                    : st.listRt ? "由 MDBList 提供" : "影评人新鲜度")
                            : "网站管理员配置 MDBList 后可获取官方评分",
                    TrackingRatingService.hasMdblistKey(a) ? null : "查看设置",
                    () -> {
                        if (hRef[0] != null) hRef[0].dismiss();
                        if (onOpenMdblistApi != null) onOpenMdblistApi.run();
                    });

        // Bonus extra ratings returned by MDBList (IMDb / Trakt / Metacritic)
        StringBuilder extras = new StringBuilder();
        if (st.imdbScore > 0) {
            extras.append(String.format(Locale.US, "IMDb %.1f", st.imdbScore));
        }
        if (st.traktScore > 0) {
            if (extras.length() > 0) extras.append("   ·   ");
            extras.append(String.format(Locale.US, "Trakt %.1f", st.traktScore));
        }
        if (st.metacritic > 0) {
            if (extras.length() > 0) extras.append("   ·   ");
            extras.append("Metacritic ").append(st.metacritic);
        }
        if (isMdblistEnabled(a) && extras.length() > 0) {
            a.gap(body, 4);
            TextView extraTv = a.text("附加口碑：" + extras, 12f, p.textSecondary);
            extraTv.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
            extraTv.setBackground(MobileTheme.subtleBg(a, 12));
            body.addView(extraTv, new LinearLayout.LayoutParams(-1, -2));
        }

        a.gap(body, 10);
        TextView manageBtn = a.text("查看评分配置", 13.5f, p.accent);
        manageBtn.setTypeface(null, Typeface.BOLD);
        manageBtn.setGravity(Gravity.CENTER);
        manageBtn.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));
        manageBtn.setBackground(
                MobileTheme.outlinedBg(
                        a,
                        MobileTheme.withAlpha(p.accent, p.isDark ? 0x24 : 0x12),
                        MobileTheme.withAlpha(p.accent, p.isDark ? 0x55 : 0x3A),
                        14));
        MobileMotion.bindPress(manageBtn, 0.97f);
        manageBtn.setOnClickListener(
                v -> {
                    if (hRef[0] != null) hRef[0].dismiss();
                    MobileAccountPage.openMedia(a, onSettingsChanged);
                });
        body.addView(manageBtn, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void addScoreDetailRow(
            MainActivity a,
            MobileTheme.Palette p,
            LinearLayout parent,
            int kind,
            String name,
            String scoreText,
            String subText,
            String actionText,
            Runnable onAction) {
        int brand = brandTintForKind(kind);
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        row.setBackground(MobileTheme.cardBg(a, 14));

        BadgeIconView icon = new BadgeIconView(a, kind);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(a.dp(26), a.dp(26));
        icLp.rightMargin = a.dp(11);
        row.addView(icon, icLp);

        LinearLayout info = a.vertical();
        LinearLayout top = a.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView nameTv = a.text(name, 14f, p.textPrimary);
        nameTv.setTypeface(null, Typeface.BOLD);
        top.addView(nameTv);
        TextView scoreTv = a.text(scoreText, 13.5f, textColorForKind(kind, p.isDark));
        scoreTv.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-2, -2);
        scLp.leftMargin = a.dp(8);
        top.addView(scoreTv, scLp);
        info.addView(top);

        TextView subTv = a.text(subText, 11.5f, p.textSecondary);
        subTv.setPadding(0, a.dp(2), 0, 0);
        subTv.setMaxLines(2);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(subTv);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        if (actionText != null && onAction != null) {
            TextView act = a.text(actionText, 12f, textColorForKind(kind, p.isDark));
            act.setTypeface(null, Typeface.BOLD);
            act.setPadding(a.dp(10), a.dp(5), a.dp(10), a.dp(5));
            act.setBackground(
                    MobileTheme.outlinedBg(
                            a,
                            MobileTheme.withAlpha(brand, p.isDark ? 0x26 : 0x16),
                            MobileTheme.withAlpha(brand, p.isDark ? 0x60 : 0x42),
                            999));
            MobileMotion.bindPress(act, 0.94f);
            act.setOnClickListener(v -> onAction.run());
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-2, -2);
            aLp.leftMargin = a.dp(8);
            row.addView(act, aLp);
        }

        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
        rLp.bottomMargin = a.dp(8);
        parent.addView(row, rLp);
    }

    // =========================================================================
    // Custom Vector Mini-Icon View (24x24 virtual canvas, anti-aliased)
    // =========================================================================

    static final class BadgeIconView extends View {
        private final int kind;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path path = new Path();

        BadgeIconView(Context context, int kind) {
            super(context);
            this.kind = kind;
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float s = Math.min(w, h) / 24f;
            float ox = (w - 24f * s) * 0.5f;
            float oy = (h - 24f * s) * 0.5f;
            c.save();
            c.translate(ox, oy);
            c.scale(s, s);
            switch (kind) {
                case KIND_DOUBAN:
                    drawDoubanIcon(c);
                    break;
                case KIND_TMDB:
                    drawTmdbIcon(c);
                    break;
                case KIND_MDBLIST:
                    drawMdblistIcon(c);
                    break;
                case KIND_IMDB:
                    drawImdbIcon(c);
                    break;
                case KIND_RT_ROTTEN:
                    drawRottenSplatIcon(c);
                    break;
                case KIND_RT_FRESH:
                default:
                    drawFreshTomatoIcon(c);
                    break;
            }
            c.restore();
        }

        /**
         * Original jade botanical seed-seal emblem for Douban: organic rounded pebble silhouette
         * with twin sprout arcs and warm inner glint.
         */
        private void drawDoubanIcon(Canvas c) {
            // Sculpted emerald pebble body
            fillPaint.setColor(0xFF059669);
            c.drawCircle(12.0f, 12.0f, 10.6f, fillPaint);
            fillPaint.setColor(0xFF10B981);
            rect.set(2.2f, 1.8f, 21.8f, 20.6f);
            c.drawOval(rect, fillPaint);

            // Minimalist geometric sprout / twin-bean silhouette
            strokePaint.setColor(0xFFF0FDF4);
            strokePaint.setStrokeWidth(2.0f);
            // Upper horizontal leaf bar
            c.drawLine(6.6f, 7.6f, 17.4f, 7.6f, strokePaint);
            // Twin curved seed pods meeting at center stem
            path.reset();
            path.moveTo(7.4f, 11.4f);
            path.quadTo(7.4f, 16.0f, 12.0f, 16.2f);
            path.quadTo(16.6f, 16.0f, 16.6f, 11.4f);
            path.close();
            fillPaint.setColor(0xFFFFFFFF);
            c.drawPath(path, fillPaint);
            // Inner jade seed-vein cut
            fillPaint.setColor(0xFF059669);
            c.drawCircle(12.0f, 13.3f, 1.45f, fillPaint);
            // Bottom grounding stroke
            strokePaint.setColor(0xFFA7F3D0);
            strokePaint.setStrokeWidth(1.6f);
            c.drawLine(7.6f, 18.6f, 16.4f, 18.6f, strokePaint);
        }

        /**
         * Original cinema aperture octa-lens emblem for TMDB: chamfered deep-ocean octagon framing
         * an electric-cyan lens ring and mint-aqua shutter play wedge.
         */
        private void drawTmdbIcon(Canvas c) {
            // Chamfered octagon base
            fillPaint.setColor(0xFF0B2545);
            path.reset();
            path.moveTo(7.6f, 1.8f);
            path.lineTo(16.4f, 1.8f);
            path.lineTo(22.2f, 7.6f);
            path.lineTo(22.2f, 16.4f);
            path.lineTo(16.4f, 22.2f);
            path.lineTo(7.6f, 22.2f);
            path.lineTo(1.8f, 16.4f);
            path.lineTo(1.8f, 7.6f);
            path.close();
            c.drawPath(path, fillPaint);

            // Outer cyan aperture ring
            strokePaint.setColor(0xFF06B6D4);
            strokePaint.setStrokeWidth(2.1f);
            c.drawCircle(12.0f, 12.0f, 6.6f, strokePaint);

            // Mint-aqua directional cinema wedge inside aperture
            fillPaint.setColor(0xFF6EE7B7);
            path.reset();
            path.moveTo(10.0f, 8.6f);
            path.lineTo(16.2f, 12.0f);
            path.lineTo(10.0f, 15.4f);
            path.close();
            c.drawPath(path, fillPaint);

            // Subtle upper-right cyan lens glint
            fillPaint.setColor(0xFF67E8F9);
            c.drawCircle(17.6f, 6.4f, 1.35f, fillPaint);
        }

        /**
         * Original indigo prism-shield ranker emblem for MDBList: sculpted diamond-shield with
         * three ascending spectrum bars and a top amber starlight pip.
         */
        private void drawMdblistIcon(Canvas c) {
            // Sculpted royal-indigo shield
            fillPaint.setColor(0xFF4F46E5);
            path.reset();
            path.moveTo(12.0f, 1.6f);
            path.lineTo(21.4f, 5.8f);
            path.lineTo(20.0f, 16.8f);
            path.lineTo(12.0f, 22.4f);
            path.lineTo(4.0f, 16.8f);
            path.lineTo(2.6f, 5.8f);
            path.close();
            c.drawPath(path, fillPaint);

            // Upper lavender sheen facet
            fillPaint.setColor(0x36FFFFFF);
            path.reset();
            path.moveTo(12.0f, 1.6f);
            path.lineTo(21.4f, 5.8f);
            path.lineTo(12.0f, 10.6f);
            path.lineTo(2.6f, 5.8f);
            path.close();
            c.drawPath(path, fillPaint);

            // 3 ascending crisp ivory spectrum columns
            fillPaint.setColor(0xFFFFFFFF);
            rect.set(6.4f, 12.4f, 8.9f, 17.6f);
            c.drawRoundRect(rect, 1.2f, 1.2f, fillPaint);
            rect.set(10.75f, 9.4f, 13.25f, 17.6f);
            c.drawRoundRect(rect, 1.2f, 1.2f, fillPaint);
            rect.set(15.1f, 11.0f, 17.6f, 17.6f);
            c.drawRoundRect(rect, 1.2f, 1.2f, fillPaint);

            // Top warm gold crown diamond
            fillPaint.setColor(0xFFFCD34D);
            path.reset();
            path.moveTo(12.0f, 4.2f);
            path.lineTo(13.8f, 6.2f);
            path.lineTo(12.0f, 8.2f);
            path.lineTo(10.2f, 6.2f);
            path.close();
            c.drawPath(path, fillPaint);
        }

        /**
         * Original sculpted amber film-ticket emblem for IMDb: notched warm-gold cinema ticket
         * with twin dark perforation stripes and luminous top spark.
         */
        private void drawImdbIcon(Canvas c) {
            fillPaint.setColor(0xFFF59E0B);
            path.reset();
            path.moveTo(4.4f, 3.6f);
            path.lineTo(19.6f, 3.6f);
            path.quadTo(21.4f, 3.6f, 21.4f, 5.4f);
            path.lineTo(21.4f, 9.6f);
            path.quadTo(19.2f, 10.4f, 19.2f, 12.0f);
            path.quadTo(19.2f, 13.6f, 21.4f, 14.4f);
            path.lineTo(21.4f, 18.6f);
            path.quadTo(21.4f, 20.4f, 19.6f, 20.4f);
            path.lineTo(4.4f, 20.4f);
            path.quadTo(2.6f, 20.4f, 2.6f, 18.6f);
            path.lineTo(2.6f, 14.4f);
            path.quadTo(4.8f, 13.6f, 4.8f, 12.0f);
            path.quadTo(4.8f, 10.4f, 2.6f, 9.6f);
            path.lineTo(2.6f, 5.4f);
            path.quadTo(2.6f, 3.6f, 4.4f, 3.6f);
            path.close();
            c.drawPath(path, fillPaint);

            // Inner cinema frame aperture & subtle starlight diamond
            fillPaint.setColor(0xFF1F2937);
            rect.set(6.8f, 8.0f, 9.2f, 16.0f);
            c.drawRoundRect(rect, 1.0f, 1.0f, fillPaint);
            rect.set(10.8f, 8.0f, 17.2f, 10.5f);
            c.drawRoundRect(rect, 1.0f, 1.0f, fillPaint);
            rect.set(10.8f, 13.5f, 15.6f, 16.0f);
            c.drawRoundRect(rect, 1.0f, 1.0f, fillPaint);
        }

        /**
         * Original origami-faceted ruby berry crest for Fresh Rotten Tomatoes: modern coral-crimson
         * faceted droplet with specular bevel and twin geometric emerald leaves.
         */
        private void drawFreshTomatoIcon(Canvas c) {
            // Faceted ruby berry body
            fillPaint.setColor(0xFFE11D48);
            path.reset();
            path.moveTo(12.0f, 6.4f);
            path.lineTo(19.6f, 10.2f);
            path.lineTo(20.6f, 16.4f);
            path.lineTo(15.6f, 21.8f);
            path.lineTo(8.4f, 21.8f);
            path.lineTo(3.4f, 16.4f);
            path.lineTo(4.4f, 10.2f);
            path.close();
            c.drawPath(path, fillPaint);

            // Left coral specular facet
            fillPaint.setColor(0xFFFB7185);
            path.reset();
            path.moveTo(12.0f, 6.4f);
            path.lineTo(4.4f, 10.2f);
            path.lineTo(8.6f, 14.8f);
            path.lineTo(12.0f, 12.2f);
            path.close();
            c.drawPath(path, fillPaint);

            // Twin geometric mint-emerald crown leaves
            fillPaint.setColor(0xFF34D399);
            path.reset();
            path.moveTo(12.0f, 7.6f);
            path.lineTo(6.6f, 4.2f);
            path.lineTo(10.4f, 3.0f);
            path.lineTo(12.0f, 6.2f);
            path.lineTo(13.6f, 3.0f);
            path.lineTo(17.4f, 4.2f);
            path.close();
            c.drawPath(path, fillPaint);
        }

        /**
         * Original fractured olive-lime crystal emblem for Rotten (<60%): geometric split hexagon
         * with chartreuse core glow.
         */
        private void drawRottenSplatIcon(Canvas c) {
            fillPaint.setColor(0xFF65A30D);
            path.reset();
            path.moveTo(12.0f, 2.2f);
            path.lineTo(16.2f, 5.4f);
            path.lineTo(21.2f, 6.8f);
            path.lineTo(19.2f, 12.4f);
            path.lineTo(21.6f, 17.6f);
            path.lineTo(15.6f, 19.0f);
            path.lineTo(12.0f, 22.4f);
            path.lineTo(8.4f, 19.0f);
            path.lineTo(2.4f, 17.6f);
            path.lineTo(4.8f, 12.4f);
            path.lineTo(2.8f, 6.8f);
            path.lineTo(7.8f, 5.4f);
            path.close();
            c.drawPath(path, fillPaint);

            // Luminous inner diamond core + split line
            fillPaint.setColor(0xFFBEF264);
            path.reset();
            path.moveTo(12.0f, 7.4f);
            path.lineTo(16.2f, 12.0f);
            path.lineTo(12.0f, 16.6f);
            path.lineTo(7.8f, 12.0f);
            path.close();
            c.drawPath(path, fillPaint);

            strokePaint.setColor(0xFF3F6212);
            strokePaint.setStrokeWidth(1.5f);
            c.drawLine(10.2f, 9.6f, 13.8f, 14.4f, strokePaint);
        }
    }
}
