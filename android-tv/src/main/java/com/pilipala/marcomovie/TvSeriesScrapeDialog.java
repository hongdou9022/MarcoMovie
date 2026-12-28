// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Interactive TV in-series scraping, manual candidate/ClearLogo selection, and episode-correction
 * hub. Works uniformly for ALL resources (subscription CMS/plugins, cloud drives, AList, Emby, and
 * local USB drives) and can be launched from either the TV Detail Screen or the Player menu.
 */
final class TvSeriesScrapeDialog {

    private static final OkHttpClient HTTP =
            new OkHttpClient.Builder()
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build();

    private static final int[] OFFSET_PRESETS = {-24, -12, -3, -2, -1, 0, 1, 2, 3, 12, 24, 36, 50};
    private static final int HUB_ROW_COUNT = 10;

    static final class MediaCandidate {
        final String source; // "tmdb", "douban", or "bangumi"
        final String subjectId;
        final String kind; // "tv" or "movie"
        final String title;
        final String originalTitle;
        final String year;
        final double score;
        final int totalEpisodes;
        final String posterUrl;
        final String backdropUrl;
        final String synopsis;

        MediaCandidate(
                String source,
                String subjectId,
                String kind,
                String title,
                String year,
                double score,
                int totalEpisodes,
                String posterUrl,
                String synopsis) {
            this(
                    source,
                    subjectId,
                    kind,
                    title,
                    "",
                    year,
                    score,
                    totalEpisodes,
                    posterUrl,
                    "",
                    synopsis);
        }

        MediaCandidate(
                String source,
                String subjectId,
                String kind,
                String title,
                String originalTitle,
                String year,
                double score,
                int totalEpisodes,
                String posterUrl,
                String backdropUrl,
                String synopsis) {
            this.source = source == null ? "" : source;
            this.subjectId = subjectId == null ? "" : subjectId;
            this.kind = kind == null ? "movie" : kind;
            this.title = title == null ? "" : title;
            this.originalTitle = originalTitle == null ? "" : originalTitle;
            this.year = year == null ? "" : year;
            this.score = score;
            this.totalEpisodes = totalEpisodes;
            this.posterUrl = posterUrl == null ? "" : posterUrl;
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.synopsis = synopsis == null ? "" : synopsis;
        }

        String sourceDisplayName() {
            if ("tmdb".equals(source)) return "TMDB";
            if ("bangumi".equals(source)) return "Bangumi";
            return "豆瓣";
        }

        String kindDisplayName() {
            if ("bangumi".equals(source)) return "动漫/剧集";
            return "tv".equals(kind) ? "剧集" : "电影";
        }

        String displayLabel() {
            StringBuilder sb = new StringBuilder();
            sb.append("[")
                    .append(sourceDisplayName())
                    .append(" · ")
                    .append(kindDisplayName())
                    .append("] ")
                    .append(title);
            if (!year.isEmpty()) sb.append(" (").append(year).append(")");
            if (score > 0.1) sb.append(String.format(Locale.US, " · %.1f分", score));
            if (totalEpisodes > 0) sb.append(" · ").append(totalEpisodes).append("集");
            return sb.toString();
        }
    }

    private TvSeriesScrapeDialog() {}

    static void show(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line activeLine,
            final Runnable onUpdated) {
        if (a == null || video == null) return;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title.trim() : "";
        final String rawYear = video.year != null ? video.year.trim() : "";

        final SeriesScrapeStore.OverrideRecord existing =
                SeriesScrapeStore.load(a, siteKey, videoId, rawTitle, rawYear);
        final SeriesScrapeStore.OverrideRecord[] recordRef = {
            existing != null ? existing : new SeriesScrapeStore.OverrideRecord()
        };

        final Cms.Line line =
                activeLine != null
                        ? activeLine
                        : (video.lines != null && !video.lines.isEmpty()
                                ? video.lines.get(0)
                                : null);
        final List<Cms.Episode> episodes =
                line != null && line.episodes != null
                        ? line.episodes
                        : Collections.<Cms.Episode>emptyList();
        final TvSeriesScraper.ScrapedLine[] scrapedRef = {
            TvSeriesScraper.scrapeLine(rawTitle, episodes, recordRef[0])
        };

        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        final TextView summaryView =
                a.text(
                        buildStatusSummary(rawTitle, episodes, scrapedRef[0], recordRef[0]),
                        13f,
                        0xffd0d6e2);
        summaryView.setLineSpacing(a.dp(3), 1f);
        summaryView.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
        body.addView(summaryView, new LinearLayout.LayoutParams(-1, -2));

        final TextView[] titleViews = new TextView[HUB_ROW_COUNT];
        final TextView[] badgeViews = new TextView[HUB_ROW_COUNT];
        final LinearLayout[] rowViews = new LinearLayout[HUB_ROW_COUNT];

        final Runnable refreshRows =
                () -> {
                    SeriesScrapeStore.OverrideRecord rec = recordRef[0];
                    scrapedRef[0] = TvSeriesScraper.scrapeLine(rawTitle, episodes, rec);
                    TvSeriesScraper.ScrapedLine sc = scrapedRef[0];
                    boolean effectiveSort =
                            rec.sortPreferenceExplicit
                                    ? rec.sortByScrapedEpisode
                                    : sc.sourceOrderScrambled;
                    summaryView.setText(buildStatusSummary(rawTitle, episodes, sc, rec));

                    String offsetText =
                            rec.episodeOffset == 0
                                    ? "0（无偏移）"
                                    : ((rec.episodeOffset > 0 ? "+" : "") + rec.episodeOffset);
                    String scrapeBadge;
                    if (rec.scrapeDisabled) {
                        scrapeBadge = "已禁用";
                    } else if ("tmdb".equals(rec.metadataSource)) {
                        scrapeBadge = "TMDB";
                    } else if ("bangumi".equals(rec.metadataSource)) {
                        scrapeBadge = "Bangumi";
                    } else if (!rec.metadataSource.isEmpty()) {
                        scrapeBadge = "豆瓣";
                    } else {
                        scrapeBadge = "去选片";
                    }
                    String logoBadge;
                    if (rec.scrapeDisabled || rec.logoDisabled) {
                        logoBadge = "仅文字";
                    } else if (rec.manualLogoSelected && !rec.logoUrl.isEmpty()) {
                        logoBadge = "已手动指定";
                    } else if (!rec.logoUrl.isEmpty()) {
                        logoBadge = "已匹配";
                    } else {
                        logoBadge = "挑选艺术字";
                    }
                    String[] titles = {
                        "🔍 手动搜索并选片绑定（TMDB / 豆瓣 / Bangumi）",
                        "🎨 手动选择艺术字（ClearLogo）",
                        "🚫 禁用本片自动刮削（恢复原始信息/分集）",
                        "🔢 集数整体偏移校正",
                        "↕ 按刮削集数智能排序",
                        "🏷 选集标题显示",
                        "🎬 隐藏预告 / 花絮 / SP 特辑",
                        "✏️ 手动校正单集集号",
                        "💬 绑定精准弹幕番剧（解决弹幕错集）",
                        "↺ 清除本剧刮削覆盖（恢复自动识别）"
                    };
                    String[] badges = {
                        scrapeBadge,
                        logoBadge,
                        rec.scrapeDisabled ? "已禁用" : "自动开启",
                        offsetText,
                        effectiveSort ? "已开启" : "已关闭",
                        rec.preferRawEpisodeNames ? "原始清理名" : "精简刮削名",
                        rec.hideSpecials ? "已隐藏" : "全部显示",
                        rec.episodeNumberOverrides.isEmpty()
                                ? "未校正"
                                : ("已校正 " + rec.episodeNumberOverrides.size() + " 集"),
                        rec.danmuAnimeId.isEmpty() ? "未绑定" : "已绑定",
                        "重置"
                    };
                    boolean[] positiveBadges = {
                        !rec.scrapeDisabled && !rec.metadataSource.isEmpty(),
                        rec.manualLogoSelected || rec.logoDisabled,
                        rec.scrapeDisabled,
                        rec.episodeOffset != 0,
                        effectiveSort,
                        rec.preferRawEpisodeNames,
                        rec.hideSpecials,
                        !rec.episodeNumberOverrides.isEmpty(),
                        !rec.danmuAnimeId.isEmpty(),
                        false
                    };
                    for (int i = 0; i < HUB_ROW_COUNT; i++) {
                        if (titleViews[i] != null) titleViews[i].setText(titles[i]);
                        if (badgeViews[i] != null) badgeViews[i].setText(badges[i]);
                        if (rowViews[i] != null) {
                            styleScrapeRow(
                                    a,
                                    rowViews[i],
                                    titleViews[i],
                                    badgeViews[i],
                                    rowViews[i].hasFocus(),
                                    positiveBadges[i]);
                        }
                    }
                };

        for (int i = 0; i < HUB_ROW_COUNT; i++) {
            final int which = i;
            final LinearLayout row = a.row();
            row.setTag("scrape-opt:" + i);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
            row.setMinimumHeight(a.dp(44));
            row.setFocusable(true);
            row.setFocusableInTouchMode(false);
            row.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(row, false);

            final TextView titleTv = a.text("", 13.5f, MainActivity.WHITE);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

            final TextView badgeTv = a.text("", 12f, 0xffd0d6e2);
            badgeTv.setSingleLine(true);
            badgeTv.setTypeface(null, Typeface.BOLD);
            badgeTv.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = a.dp(10);
            row.addView(badgeTv, blp);

            rowViews[i] = row;
            titleViews[i] = titleTv;
            badgeViews[i] = badgeTv;

            row.setOnFocusChangeListener((v, f) -> refreshRows.run());
            row.setOnClickListener(
                    v -> {
                        SeriesScrapeStore.OverrideRecord rec = recordRef[0];
                        final Runnable onSubUpdated =
                                () -> {
                                    refreshRows.run();
                                    if (onUpdated != null) onUpdated.run();
                                };
                        if (which == 0) {
                            if (a.privateMode) {
                                a.toast("隐私空间模式下不联网刮削");
                                return;
                            }
                            showMetadataSearchPrompt(a, site, video, line, rec, onSubUpdated);
                        } else if (which == 1) {
                            if (a.privateMode) {
                                a.toast("隐私空间模式下不联网拉取艺术字");
                                return;
                            }
                            showClearLogoPickerEntry(
                                    a, siteKey, videoId, rawTitle, video, rec, onSubUpdated);
                        } else if (which == 2) {
                            rec.scrapeDisabled = !rec.scrapeDisabled;
                            if (rec.scrapeDisabled) {
                                rec.preferRawEpisodeNames = true;
                                a.toast("已禁用本片自动刮削，恢复原始片名、艺术字关闭与原始分集");
                            } else {
                                a.toast("已恢复本片自动刮削");
                            }
                            SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        } else if (which == 3) {
                            showOffsetPicker(a, siteKey, videoId, rawTitle, rec, onSubUpdated);
                        } else if (which == 4) {
                            boolean curSort =
                                    rec.sortPreferenceExplicit
                                            ? rec.sortByScrapedEpisode
                                            : scrapedRef[0].sourceOrderScrambled;
                            rec.sortPreferenceExplicit = true;
                            rec.sortByScrapedEpisode = !curSort;
                            SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);
                            a.toast(rec.sortByScrapedEpisode ? "已开启按刮削集数智能排序" : "已切换为片源原始顺序");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        } else if (which == 5) {
                            rec.preferRawEpisodeNames = !rec.preferRawEpisodeNames;
                            SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);
                            a.toast(
                                    rec.preferRawEpisodeNames
                                            ? "已切换为原始清理名显示（适合复杂综艺/合集）"
                                            : "已恢复自动刮削精简名显示");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        } else if (which == 6) {
                            rec.hideSpecials = !rec.hideSpecials;
                            SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);
                            a.toast(rec.hideSpecials ? "已隐藏预告与特辑" : "已恢复显示全部条目");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        } else if (which == 7) {
                            showEpisodeManualCorrectList(
                                    a, siteKey, videoId, rawTitle, line, rec, onSubUpdated);
                        } else if (which == 8) {
                            showDanmuAnimeBinder(a, siteKey, videoId, rawTitle, rec, onSubUpdated);
                        } else if (which == 9) {
                            SeriesScrapeStore.remove(a, siteKey, videoId, rawTitle);
                            recordRef[0] = new SeriesScrapeStore.OverrideRecord();
                            a.toast("已清除本剧刮削覆盖，恢复自动识别");
                            refreshRows.run();
                            row.requestFocus();
                            if (onUpdated != null) onUpdated.run();
                        }
                    });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = a.dp(6);
            body.addView(row, rlp);
        }
        refreshRows.run();

        new AppDialog.Builder(a)
                .setTitle("作品手动刮削、艺术字与集数校正")
                .setWide(true)
                .setView(body)
                .setNegativeButton("关闭", null)
                .show();
    }

    private static String buildStatusSummary(
            String rawTitle,
            List<Cms.Episode> episodes,
            TvSeriesScraper.ScrapedLine scraped,
            SeriesScrapeStore.OverrideRecord record) {
        StringBuilder msg = new StringBuilder();
        msg.append("作品：")
                .append(
                        (!record.scrapeDisabled && !record.matchedTitle.isEmpty())
                                ? record.matchedTitle
                                : TvSeriesScraper.cleanWorkTitle(rawTitle));
        if (record.scrapeDisabled) {
            msg.append("（已禁用自动刮削）");
        } else if (!record.metadataSource.isEmpty()) {
            String src =
                    "tmdb".equals(record.metadataSource)
                            ? "TMDB"
                            : ("bangumi".equals(record.metadataSource) ? "Bangumi" : "豆瓣");
            msg.append("（已手动绑定：").append(src);
            if (!record.year.isEmpty()) msg.append(" · ").append(record.year);
            msg.append("）");
        }
        if (record.logoDisabled) {
            msg.append(" · 艺术字：已关闭");
        } else if (record.manualLogoSelected && !record.logoUrl.isEmpty()) {
            msg.append(" · 艺术字：已手动指定");
        }
        msg.append("\n当前线路：共 ")
                .append(episodes.size())
                .append(" 项（识别正片 ")
                .append(scraped.regularCount)
                .append(scraped.isVarietyLine ? " 期" : " 集");
        if (scraped.specialCount > 0) {
            msg.append("，特辑/预告 ").append(scraped.specialCount).append(" 项");
        }
        msg.append("）");
        if (scraped.isVarietyLine) {
            msg.append(" · 综艺/分期模式");
        }
        if (scraped.sourceOrderScrambled) {
            msg.append(" · 检测到片源乱序");
        }
        if (record.episodeOffset != 0) {
            msg.append("\n集数偏移：")
                    .append(record.episodeOffset > 0 ? "+" : "")
                    .append(record.episodeOffset);
        }
        if (!record.danmuAnimeId.isEmpty()) {
            msg.append("\n已绑定弹幕番剧：")
                    .append(
                            record.danmuTitleOverride.isEmpty()
                                    ? record.danmuAnimeId
                                    : record.danmuTitleOverride);
        }
        return msg.toString();
    }

    private static void styleScrapeRow(
            MainActivity a,
            LinearLayout row,
            TextView titleTv,
            TextView badgeTv,
            boolean focused,
            boolean positive) {
        row.setBackground(
                TvV17Surface.rounded(
                        focused ? 0xfff5f5f7 : 0x18ffffff,
                        a.dp(12),
                        focused ? 0xffffffff : 0x24ffffff,
                        Math.max(1, a.dp(focused ? 1.5f : 1f))));
        row.setScaleX(focused && !a.reduced ? 1.012f : 1f);
        row.setScaleY(focused && !a.reduced ? 1.012f : 1f);
        if (titleTv != null) {
            titleTv.setTextColor(focused ? MainActivity.DARK : MainActivity.WHITE);
            titleTv.setTypeface(null, focused ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (badgeTv != null) {
            if (focused) {
                badgeTv.setBackground(TvV17Surface.rounded(0x1f000000, a.dp(999), 0x33000000, 1));
                badgeTv.setTextColor(MainActivity.DARK);
            } else if (positive) {
                badgeTv.setBackground(TvV17Surface.rounded(0x3330d158, a.dp(999), 0x7330d158, 1));
                badgeTv.setTextColor(0xff4ade80);
            } else {
                badgeTv.setBackground(TvV17Surface.rounded(0x1effffff, a.dp(999), 0x26ffffff, 1));
                badgeTv.setTextColor(0xffd0d6e2);
            }
        }
    }

    // =========================================================================
    // Visual ClearLogo Picker (Manual artwork selection & disable option)
    // =========================================================================

    private static void showClearLogoPickerEntry(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        if (!record.tmdbId.isEmpty()
                && ("movie".equals(record.mediaType) || "tv".equals(record.mediaType))) {
            loadAndShowLogosForTmdbWork(
                    a,
                    siteKey,
                    videoId,
                    rawTitle,
                    video,
                    record.mediaType,
                    record.tmdbId,
                    !record.matchedTitle.isEmpty()
                            ? record.matchedTitle
                            : TvSeriesScraper.cleanWorkTitle(rawTitle),
                    record,
                    onUpdated);
            return;
        }
        String defaultQuery =
                !record.matchedTitle.isEmpty()
                        ? record.matchedTitle
                        : TvSeriesScraper.cleanWorkTitle(rawTitle);
        searchTmdbWorksForLogoPicker(
                a, siteKey, videoId, rawTitle, video, defaultQuery, record, onUpdated);
    }

    private static void showLogoKeywordPrompt(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final String initialQuery,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(initialQuery);
        input.setSelection(initialQuery.length());
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入准确作品名（如 哈利波特与魔法石 / 哈利波特）");
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        LinearLayout box = a.vertical();
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        box.addView(
                TvQrInputHelper.wrap(a, input, "艺术字搜索关键词"), new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("按关键词搜索艺术字（TMDB）")
                .setMessage("输入完整片名可精确区分系列合集与单部电影，随后可预览并挑选官方透明艺术字。")
                .setView(box)
                .setPositiveButton(
                        "搜索作品",
                        (d, w) -> {
                            String q = input.getText().toString().trim();
                            if (q.isEmpty()) q = initialQuery;
                            searchTmdbWorksForLogoPicker(
                                    a, siteKey, videoId, rawTitle, video, q, record, onUpdated);
                        })
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    private static void searchTmdbWorksForLogoPicker(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final String query,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        a.toast("正在检索「" + query + "」的 TMDB 作品…");
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    final List<MediaCandidate> tmdbHits = searchTmdbAllModes(a, query);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || ticket != a.generation) return;
                                if (tmdbHits.isEmpty()) {
                                    // Still allow disabling ClearLogo or retrying with another
                                    // keyword
                                    showVisualClearLogoList(
                                            a,
                                            siteKey,
                                            videoId,
                                            rawTitle,
                                            video,
                                            "",
                                            "",
                                            query,
                                            Collections.<TvPublicLogoGallery.LogoChoice>emptyList(),
                                            record,
                                            onUpdated);
                                    return;
                                }
                                if (tmdbHits.size() == 1) {
                                    MediaCandidate only = tmdbHits.get(0);
                                    loadAndShowLogosForTmdbWork(
                                            a,
                                            siteKey,
                                            videoId,
                                            rawTitle,
                                            video,
                                            only.kind,
                                            only.subjectId,
                                            only.title,
                                            record,
                                            onUpdated);
                                    return;
                                }
                                showTmdbWorkSelectorForLogos(
                                        a, siteKey, videoId, rawTitle, video, query, tmdbHits,
                                        record, onUpdated);
                            });
                });
    }

    private static void showTmdbWorkSelectorForLogos(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final String query,
            final List<MediaCandidate> hits,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        TextView tip = a.text("先选择对应的准确条目（可区分系列与单部电影），再挑选该作品下的透明艺术字：", 12.5f, 0xffd0d6e2);
        tip.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
        body.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        final AppDialog[] holder = {null};
        for (int i = 0; i < hits.size(); i++) {
            final MediaCandidate c = hits.get(i);
            LinearLayout card = buildCandidateCard(a, c, query, video != null ? video.year : "");
            card.setOnClickListener(
                    v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        loadAndShowLogosForTmdbWork(
                                a,
                                siteKey,
                                videoId,
                                rawTitle,
                                video,
                                c.kind,
                                c.subjectId,
                                c.title,
                                record,
                                onUpdated);
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = a.dp(8);
            body.addView(card, lp);
        }

        holder[0] =
                new AppDialog.Builder(a)
                        .setTitle("选择艺术字所属作品（" + hits.size() + "）")
                        .setWide(true)
                        .setView(body)
                        .setPositiveButton(
                                "更换关键词",
                                (d, w) ->
                                        showLogoKeywordPrompt(
                                                a, siteKey, videoId, rawTitle, video, query, record,
                                                onUpdated))
                        .setNegativeButton("取消", null)
                        .show();
    }

    private static void loadAndShowLogosForTmdbWork(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final String mediaType,
            final String tmdbId,
            final String workTitle,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        a.toast("正在获取「" + workTitle + "」的官方艺术字…");
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    final List<TvPublicLogoGallery.LogoChoice> choices =
                            TvTmdbArtworkClient.fetchLogoCandidatesById(a, mediaType, tmdbId);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || ticket != a.generation) return;
                                showVisualClearLogoList(
                                        a, siteKey, videoId, rawTitle, video, mediaType, tmdbId,
                                        workTitle, choices, record, onUpdated);
                            });
                });
    }

    private static void showVisualClearLogoList(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final String mediaType,
            final String tmdbId,
            final String workTitle,
            final List<TvPublicLogoGallery.LogoChoice> choices,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        String headerMsg =
                choices.isEmpty()
                        ? "未从 TMDB 获取到「" + workTitle + "」的透明艺术字，可更换关键词或选择仅显示书法文字标题。"
                        : "作品「" + workTitle + "」共找到 " + choices.size() + " 个官方透明艺术字，上下方向键预览并按确认应用：";
        TextView tip = a.text(headerMsg, 12.5f, 0xffd0d6e2);
        tip.setLineSpacing(a.dp(3), 1f);
        tip.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
        body.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        final AppDialog[] holder = {null};
        final int limit = Math.min(18, choices.size());
        for (int i = 0; i < limit; i++) {
            final TvPublicLogoGallery.LogoChoice choice = choices.get(i);
            final boolean isCurrent =
                    !record.logoDisabled
                            && !record.logoUrl.isEmpty()
                            && choice.url.equals(record.logoUrl);

            final LinearLayout card = a.row();
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
            card.setMinimumHeight(a.dp(74));
            card.setFocusable(true);
            card.setFocusableInTouchMode(false);
            card.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(card, false);

            FrameLayout previewBox = new FrameLayout(a);
            previewBox.setBackground(TvV17Surface.rounded(0xcc111622, a.dp(10), 0x33ffffff, 1));
            previewBox.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6));
            ImageView logoIv = new ImageView(a);
            logoIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            previewBox.addView(logoIv, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(a.dp(220), a.dp(56));
            card.addView(previewBox, plp);

            LinearLayout metaCol = a.vertical();
            metaCol.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, -2, 1f);
            mlp.leftMargin = a.dp(14);
            card.addView(metaCol, mlp);

            final TextView lbl =
                    a.text((isCurrent ? "✓ " : "") + choice.label(), 14f, MainActivity.WHITE);
            lbl.setTypeface(null, Typeface.BOLD);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            metaCol.addView(lbl, new LinearLayout.LayoutParams(-1, -2));

            final TextView sub = a.text(isCurrent ? "当前使用中的艺术字" : "按确认立即应用此艺术字", 11.5f, 0xff9aa5b8);
            sub.setSingleLine(true);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.topMargin = a.dp(4);
            metaCol.addView(sub, slp);

            styleLogoCard(a, card, lbl, sub, false, isCurrent);
            card.setOnFocusChangeListener((v, f) -> styleLogoCard(a, card, lbl, sub, f, isCurrent));

            ImageLoader.loadTransparentArtworkBitmap(
                    a,
                    choice.url,
                    a.dp(220),
                    a.dp(56),
                    a.generation,
                    0,
                    null,
                    bmp -> {
                        if (bmp != null && !bmp.isRecycled()) {
                            logoIv.setImageBitmap(bmp);
                        }
                    });

            card.setOnClickListener(
                    v -> {
                        record.scrapeDisabled = false;
                        record.logoDisabled = false;
                        record.manualLogoSelected = true;
                        record.logoUrl = choice.url;
                        if (!tmdbId.isEmpty() && !mediaType.isEmpty()) {
                            record.tmdbId = tmdbId;
                            record.mediaType = mediaType;
                        }
                        SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                        if (!workTitle.isEmpty()) {
                            SeriesScrapeStore.saveArtworkOverride(
                                    a, siteKey, videoId, workTitle, record.backdropUrl, choice.url);
                        }
                        a.toast("已切换艺术字：" + choice.label());
                        if (holder[0] != null) holder[0].dismiss();
                        if (onUpdated != null) onUpdated.run();
                    });

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.bottomMargin = a.dp(8);
            body.addView(card, clp);
        }

        // Option: Disable ClearLogo completely (use clean calligraphy text title)
        final LinearLayout textOnlyRow = a.row();
        textOnlyRow.setGravity(Gravity.CENTER_VERTICAL);
        textOnlyRow.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        textOnlyRow.setMinimumHeight(a.dp(48));
        textOnlyRow.setFocusable(true);
        textOnlyRow.setFocusableInTouchMode(false);
        textOnlyRow.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(textOnlyRow, false);
        final TextView textOnlyTitle = a.text("🔤 不使用艺术字（仅显示书法文字标题）", 13.5f, MainActivity.WHITE);
        textOnlyRow.addView(textOnlyTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        final TextView textOnlyBadge = a.text(record.logoDisabled ? "当前生效" : "切换", 12f, 0xffd0d6e2);
        textOnlyBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        textOnlyRow.addView(textOnlyBadge, new LinearLayout.LayoutParams(-2, -2));
        styleScrapeRow(a, textOnlyRow, textOnlyTitle, textOnlyBadge, false, record.logoDisabled);
        textOnlyRow.setOnFocusChangeListener(
                (v, f) ->
                        styleScrapeRow(
                                a,
                                textOnlyRow,
                                textOnlyTitle,
                                textOnlyBadge,
                                f,
                                record.logoDisabled));
        textOnlyRow.setOnClickListener(
                v -> {
                    record.logoDisabled = true;
                    record.manualLogoSelected = false;
                    record.logoUrl = "";
                    SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                    a.toast("已关闭本片艺术字，改为显示书法文字标题");
                    if (holder[0] != null) holder[0].dismiss();
                    if (onUpdated != null) onUpdated.run();
                });
        body.addView(textOnlyRow, new LinearLayout.LayoutParams(-1, -2));

        holder[0] =
                new AppDialog.Builder(a)
                        .setTitle("手动选择艺术字（ClearLogo）")
                        .setWide(true)
                        .setView(body)
                        .setPositiveButton(
                                "更换关键词/作品",
                                (d, w) ->
                                        showLogoKeywordPrompt(
                                                a, siteKey, videoId, rawTitle, video, workTitle,
                                                record, onUpdated))
                        .setNegativeButton("关闭", null)
                        .show();
    }

    private static void styleLogoCard(
            MainActivity a,
            LinearLayout card,
            TextView titleTv,
            TextView subTv,
            boolean focused,
            boolean selected) {
        card.setBackground(
                TvV17Surface.rounded(
                        focused ? 0xfff5f5f7 : (selected ? 0x2630d158 : 0x18ffffff),
                        a.dp(12),
                        focused ? 0xffffffff : (selected ? 0x8030d158 : 0x28ffffff),
                        Math.max(1, a.dp(focused ? 1.5f : 1f))));
        card.setScaleX(focused && !a.reduced ? 1.012f : 1f);
        card.setScaleY(focused && !a.reduced ? 1.012f : 1f);
        titleTv.setTextColor(focused ? MainActivity.DARK : MainActivity.WHITE);
        subTv.setTextColor(focused ? 0xff455064 : (selected ? 0xff4ade80 : 0xff9aa5b8));
    }

    // =========================================================================
    // Episode Offset & Manual Episode Numbering
    // =========================================================================

    private static void showOffsetPicker(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        String[] labels = new String[OFFSET_PRESETS.length];
        int checked = 5;
        for (int i = 0; i < OFFSET_PRESETS.length; i++) {
            int v = OFFSET_PRESETS[i];
            if (v == record.episodeOffset) checked = i;
            if (v == 0) {
                labels[i] = "0（不偏移 / 默认）";
            } else if (v > 0) {
                labels[i] = "+" + v + " 集（例如源第1集实际为第" + (1 + v) + "集）";
            } else {
                labels[i] = v + " 集（例如源多出 " + (-v) + " 个前导项）";
            }
        }
        new AppDialog.Builder(a)
                .setTitle("集数整体偏移校正")
                .setMessage("当多季连播或片源缺少前导集导致整体错位时，可统一修正显示集号与弹幕匹配集号。")
                .setSingleChoiceItems(
                        labels,
                        checked,
                        (d, idx) -> {
                            record.episodeOffset = OFFSET_PRESETS[idx];
                            SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                            a.toast(
                                    record.episodeOffset == 0
                                            ? "已恢复集数偏移为 0"
                                            : "已设置集数偏移："
                                                    + (record.episodeOffset > 0 ? "+" : "")
                                                    + record.episodeOffset);
                            if (onUpdated != null) onUpdated.run();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void showEpisodeManualCorrectList(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Line line,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        if (line == null || line.episodes == null || line.episodes.isEmpty()) {
            a.toast("当前线路没有可校正的剧集");
            return;
        }
        final TvSeriesScraper.ScrapedLine scraped =
                TvSeriesScraper.scrapeLine(rawTitle, line.episodes, record);
        final int count = Math.min(scraped.episodes.size(), 200);
        String[] labels = new String[count];
        for (int i = 0; i < count; i++) {
            TvSeriesScraper.ScrapedEpisode ep = scraped.episodes.get(i);
            String recognized =
                    ep.isSpecial
                            ? ("特辑：" + ep.specialLabel)
                            : (ep.episodeNumber > 0
                                    ? ep.cleanDisplayLabel + (ep.manualOverride ? "（已手动指定）" : "")
                                    : "未识别集号");
            labels[i] = (i + 1) + ". " + ep.rawName + "  →  " + recognized;
        }
        new AppDialog.Builder(a)
                .setTitle("选择要校正集号的条目")
                .setWide(true)
                .setItems(
                        labels,
                        (d, idx) ->
                                showSingleEpisodeNumberInput(
                                        a,
                                        siteKey,
                                        videoId,
                                        rawTitle,
                                        line,
                                        idx,
                                        scraped.episodes.get(idx),
                                        record,
                                        onUpdated))
                .setNegativeButton("返回", null)
                .show();
    }

    private static void showSingleEpisodeNumberInput(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Line line,
            final int sourceIndex,
            final TvSeriesScraper.ScrapedEpisode current,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        final EditText input = new EditText(a);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入真实集号（如 5，留空则恢复自动识别）");
        if (current != null && current.episodeNumber > 0) {
            input.setText(String.valueOf(current.episodeNumber));
            input.setSelection(input.getText().length());
        }
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        LinearLayout box = a.vertical();
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        box.addView(
                TvQrInputHelper.wrap(a, input, "单集真实集号"), new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("校正单集集号")
                .setMessage("原始条目：" + (current != null ? current.rawName : ""))
                .setView(box)
                .setPositiveButton(
                        "保存",
                        (d, w) -> {
                            String val = input.getText().toString().trim();
                            if (val.isEmpty()) {
                                record.episodeNumberOverrides.remove(sourceIndex);
                                a.toast("已清除该集手动覆盖");
                            } else {
                                int num = TvSeriesScraper.parsePositiveInt(val);
                                if (num <= 0 || num > 5000) {
                                    a.toast("请输入 1–5000 之间的有效集号");
                                    return;
                                }
                                record.episodeNumberOverrides.put(sourceIndex, num);
                                a.toast("已将该集校正为第 " + num + " 集");
                            }
                            SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                            if (onUpdated != null) onUpdated.run();
                        })
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    // =========================================================================
    // Manual Work Search, Rich D-pad Selector & Confirmation Preview
    // =========================================================================

    private static void showMetadataSearchPrompt(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line line,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        final String defaultQuery =
                !record.matchedTitle.isEmpty()
                        ? record.matchedTitle
                        : TvSeriesScraper.cleanWorkTitle(video.title);
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(defaultQuery);
        input.setSelection(defaultQuery.length());
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入准确作品名（支持 TMDB / 豆瓣 / Bangumi 联合选片）");
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        LinearLayout box = a.vertical();
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        box.addView(
                TvQrInputHelper.wrap(a, input, "剧集刮削关键词"), new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("手动搜索并选片绑定")
                .setMessage("同时检索 TMDB、豆瓣与 Bangumi，可手动挑选准确作品（支持精确区分系列与单部电影、查看详情并选择官方艺术字）。")
                .setView(box)
                .setPositiveButton(
                        "搜索候选作品",
                        (d, w) -> {
                            String q = input.getText().toString().trim();
                            if (q.isEmpty()) q = defaultQuery;
                            runMetadataSearch(a, site, video, q, record, onUpdated);
                        })
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    private static void runMetadataSearch(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final String query,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        a.toast("正在联合检索「" + query + "」…");
        final int ticket = a.generation;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title.trim() : "";

        a.worker.execute(
                () -> {
                    final List<MediaCandidate> candidates =
                            searchAllMetadataSources(a, query, video);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || ticket != a.generation) return;
                                if (candidates.isEmpty()) {
                                    a.toast("未检索到匹配作品，可调整或缩短关键词重试");
                                    return;
                                }
                                showRichCandidateSelector(
                                        a,
                                        siteKey,
                                        videoId,
                                        rawTitle,
                                        video,
                                        query,
                                        candidates,
                                        record,
                                        onUpdated);
                            });
                });
    }

    private static void showRichCandidateSelector(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final String query,
            final List<MediaCandidate> candidates,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        TextView tip = a.text("按上下键浏览候选结果，按确认查看详情并绑定（TMDB 条目支持精确绑定官方透明艺术字）：", 12.5f, 0xffd0d6e2);
        tip.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
        body.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        final AppDialog[] selectorHolder = {null};
        final String targetYear = video != null && video.year != null ? video.year : "";
        final int limit = Math.min(18, candidates.size());
        for (int i = 0; i < limit; i++) {
            final MediaCandidate cand = candidates.get(i);
            LinearLayout card = buildCandidateCard(a, cand, query, targetYear);
            card.setOnClickListener(
                    v ->
                            showCandidateConfirmDialog(
                                    a,
                                    siteKey,
                                    videoId,
                                    rawTitle,
                                    video,
                                    cand,
                                    record,
                                    selectorHolder[0],
                                    onUpdated));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = a.dp(8);
            body.addView(card, lp);
        }

        selectorHolder[0] =
                new AppDialog.Builder(a)
                        .setTitle("手动选择匹配作品（" + candidates.size() + "）")
                        .setWide(true)
                        .setView(body)
                        .setNegativeButton("返回", null)
                        .show();
    }

    private static LinearLayout buildCandidateCard(
            MainActivity a, MediaCandidate cand, String query, String targetYear) {
        final LinearLayout card = a.vertical();
        card.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        card.setFocusable(true);
        card.setFocusableInTouchMode(false);
        card.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(card, false);

        LinearLayout topRow = a.row();
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(topRow, new LinearLayout.LayoutParams(-1, -2));

        final TextView srcPill = a.text(cand.sourceDisplayName(), 11f, MainActivity.WHITE);
        srcPill.setTypeface(null, Typeface.BOLD);
        srcPill.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
        int srcColor =
                "tmdb".equals(cand.source)
                        ? 0x4401b4e4
                        : ("bangumi".equals(cand.source) ? 0x44f09199 : 0x4430d158);
        srcPill.setBackground(TvV17Surface.rounded(srcColor, a.dp(6), 0x44ffffff, 1));
        topRow.addView(srcPill, new LinearLayout.LayoutParams(-2, -2));

        final TextView kindPill = a.text(cand.kindDisplayName(), 11f, 0xffd0d6e2);
        kindPill.setPadding(a.dp(7), a.dp(2), a.dp(7), a.dp(2));
        kindPill.setBackground(TvV17Surface.rounded(0x22ffffff, a.dp(6), 0x28ffffff, 1));
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(-2, -2);
        klp.leftMargin = a.dp(6);
        topRow.addView(kindPill, klp);

        boolean exact = isExactCandidateMatch(cand, query, targetYear);
        if (exact) {
            TextView exactPill = a.text("精确匹配", 11f, 0xff4ade80);
            exactPill.setTypeface(null, Typeface.BOLD);
            exactPill.setPadding(a.dp(7), a.dp(2), a.dp(7), a.dp(2));
            exactPill.setBackground(TvV17Surface.rounded(0x3330d158, a.dp(6), 0x8030d158, 1));
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-2, -2);
            elp.leftMargin = a.dp(6);
            topRow.addView(exactPill, elp);
        }

        final TextView titleTv = a.text(cand.title, 14.5f, MainActivity.WHITE);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.leftMargin = a.dp(10);
        topRow.addView(titleTv, tlp);

        StringBuilder meta = new StringBuilder();
        if (!cand.year.isEmpty()) meta.append(cand.year);
        if (cand.score > 0.1) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(String.format(Locale.US, "%.1f分", cand.score));
        }
        if (cand.totalEpisodes > 0) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(cand.totalEpisodes).append("集");
        }
        if (!cand.originalTitle.isEmpty() && !cand.originalTitle.equalsIgnoreCase(cand.title)) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(cand.originalTitle);
        }
        if (!cand.synopsis.isEmpty()) {
            if (meta.length() > 0) meta.append(" — ");
            meta.append(cand.synopsis.replace('\n', ' '));
        }
        final TextView metaTv = a.text(meta.toString(), 11.5f, 0xffa6b0c3);
        metaTv.setSingleLine(true);
        metaTv.setEllipsize(TextUtils.TruncateAt.END);
        if (meta.length() > 0) {
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = a.dp(5);
            card.addView(metaTv, mlp);
        }

        styleCandidateCard(a, card, titleTv, metaTv, false, exact);
        card.setOnFocusChangeListener(
                (v, f) -> styleCandidateCard(a, card, titleTv, metaTv, f, exact));
        return card;
    }

    private static void styleCandidateCard(
            MainActivity a,
            LinearLayout card,
            TextView titleTv,
            TextView metaTv,
            boolean focused,
            boolean exact) {
        card.setBackground(
                TvV17Surface.rounded(
                        focused ? 0xfff5f5f7 : (exact ? 0x2030d158 : 0x18ffffff),
                        a.dp(12),
                        focused ? 0xffffffff : (exact ? 0x6630d158 : 0x26ffffff),
                        Math.max(1, a.dp(focused ? 1.5f : 1f))));
        card.setScaleX(focused && !a.reduced ? 1.012f : 1f);
        card.setScaleY(focused && !a.reduced ? 1.012f : 1f);
        titleTv.setTextColor(focused ? MainActivity.DARK : MainActivity.WHITE);
        metaTv.setTextColor(focused ? 0xff455064 : 0xffa6b0c3);
    }

    static boolean isExactCandidateMatch(MediaCandidate cand, String query, String targetYear) {
        if (cand == null || query == null) return false;
        String qKey =
                TvPublicLogoGallery.titleKey(TvTitleNormalizer.normalizeTitleForBackdrop(query));
        String cKey = TvPublicLogoGallery.titleKey(cand.title);
        String oKey = TvPublicLogoGallery.titleKey(cand.originalTitle);
        boolean titleExact = !qKey.isEmpty() && (qKey.equals(cKey) || qKey.equals(oKey));
        if (!titleExact) return false;
        String wantYear = DoubanScoreRepository.extractYear(targetYear);
        String candYear = DoubanScoreRepository.extractYear(cand.year);
        return wantYear.isEmpty() || candYear.isEmpty() || wantYear.equals(candYear);
    }

    private static void showCandidateConfirmDialog(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final MediaCandidate cand,
            final SeriesScrapeStore.OverrideRecord record,
            final AppDialog selectorToClose,
            final Runnable onUpdated) {
        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4));

        LinearLayout headerRow = a.row();
        headerRow.setGravity(Gravity.TOP);
        body.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

        if (!cand.posterUrl.isEmpty()) {
            ImageView posterIv = new ImageView(a);
            posterIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterIv.setBackground(TvV17Surface.rounded(0x22ffffff, a.dp(8), 0x30ffffff, 1));
            a.poster(cand.posterUrl, posterIv, true);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(a.dp(88), a.dp(128));
            plp.rightMargin = a.dp(14);
            headerRow.addView(posterIv, plp);
        }

        LinearLayout infoCol = a.vertical();
        headerRow.addView(infoCol, new LinearLayout.LayoutParams(0, -2, 1f));

        StringBuilder metaLines = new StringBuilder();
        metaLines
                .append("来源：")
                .append(cand.sourceDisplayName())
                .append(" · ")
                .append(cand.kindDisplayName());
        if (!cand.year.isEmpty()) metaLines.append(" · ").append(cand.year);
        if (cand.score > 0.1) {
            metaLines.append(String.format(Locale.US, " · %.1f 分", cand.score));
        }
        if (cand.totalEpisodes > 0)
            metaLines.append(" · 共 ").append(cand.totalEpisodes).append(" 集");
        if (!cand.originalTitle.isEmpty() && !cand.originalTitle.equalsIgnoreCase(cand.title)) {
            metaLines.append("\n原名：").append(cand.originalTitle);
        }
        if ("tmdb".equals(cand.source)) {
            metaLines.append("\nTMDB ID：").append(cand.kind).append("/").append(cand.subjectId);
        }
        TextView metaTv = a.text(metaLines.toString(), 13f, 0xffd0d6e2);
        metaTv.setLineSpacing(a.dp(3), 1f);
        infoCol.addView(metaTv, new LinearLayout.LayoutParams(-1, -2));

        if (!cand.synopsis.isEmpty()) {
            TextView synTv = a.text(cand.synopsis, 12.5f, 0xff9aa5b8);
            synTv.setMaxLines(4);
            synTv.setEllipsize(TextUtils.TruncateAt.END);
            synTv.setLineSpacing(a.dp(2), 1f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.topMargin = a.dp(8);
            infoCol.addView(synTv, slp);
        }

        final AppDialog[] confirmHolder = {null};
        final LinearLayout pickLogoBtn = a.row();
        pickLogoBtn.setGravity(Gravity.CENTER_VERTICAL);
        pickLogoBtn.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        pickLogoBtn.setFocusable(true);
        pickLogoBtn.setFocusableInTouchMode(false);
        pickLogoBtn.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(pickLogoBtn, false);
        final TextView pickLogoTitle = a.text("🎨 确认绑定并立刻手动挑选该作品的艺术字", 13.5f, MainActivity.WHITE);
        pickLogoBtn.addView(pickLogoTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        final TextView pickLogoBadge = a.text("推荐", 12f, 0xff4ade80);
        pickLogoBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        pickLogoBtn.addView(pickLogoBadge, new LinearLayout.LayoutParams(-2, -2));
        styleScrapeRow(a, pickLogoBtn, pickLogoTitle, pickLogoBadge, false, true);
        pickLogoBtn.setOnFocusChangeListener(
                (v, f) -> styleScrapeRow(a, pickLogoBtn, pickLogoTitle, pickLogoBadge, f, true));
        pickLogoBtn.setOnClickListener(
                v -> {
                    if (confirmHolder[0] != null) confirmHolder[0].dismiss();
                    if (selectorToClose != null) selectorToClose.dismiss();
                    applyCandidateAsync(
                            a, siteKey, videoId, rawTitle, video, cand, record, true, onUpdated);
                });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = a.dp(12);
        body.addView(pickLogoBtn, blp);

        confirmHolder[0] =
                new AppDialog.Builder(a)
                        .setTitle("确认绑定「" + cand.title + "」")
                        .setWide(true)
                        .setView(body)
                        .setPositiveButton(
                                "直接确认绑定",
                                (d, w) -> {
                                    if (selectorToClose != null) selectorToClose.dismiss();
                                    applyCandidateAsync(
                                            a, siteKey, videoId, rawTitle, video, cand, record,
                                            false, onUpdated);
                                })
                        .setNegativeButton("重新选择", null)
                        .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                        .show();
    }

    private static void applyCandidateAsync(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final Cms.Video video,
            final MediaCandidate cand,
            final SeriesScrapeStore.OverrideRecord record,
            final boolean openLogoPickerAfter,
            final Runnable onUpdated) {
        a.toast("正在同步「" + cand.title + "」资料与艺术字…");
        a.worker.execute(
                () -> {
                    Map<Integer, String> epTitles = new LinkedHashMap<>();
                    String poster = cand.posterUrl;
                    String backdropUrl = cand.backdropUrl;
                    String synopsis = cand.synopsis;
                    double score = cand.score;
                    int totalEps = cand.totalEpisodes;
                    String year = cand.year;
                    String resolvedTmdbId = "tmdb".equals(cand.source) ? cand.subjectId : "";
                    String resolvedMediaType = cand.kind;
                    String logoUrl = "";

                    if ("tmdb".equals(cand.source)) {
                        if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                            TvTmdbArtworkClient.ArtworkResult byId =
                                    TvTmdbArtworkClient.resolveArtworkById(
                                            a, cand.kind, cand.subjectId, cand.title);
                            if (byId != null) {
                                if (byId.hasPoster()) poster = byId.posterUrl;
                                if (byId.hasBackdrop()) backdropUrl = byId.backdropUrl;
                                if (byId.hasLogo()) logoUrl = byId.logoUrl;
                            }
                        }
                        if (logoUrl.isEmpty()) {
                            List<TvPublicLogoGallery.LogoChoice> choices =
                                    TvPublicLogoGallery.listLogoCandidatesById(
                                            cand.kind, cand.subjectId);
                            if (!choices.isEmpty()) logoUrl = choices.get(0).url;
                        }
                    } else if ("bangumi".equals(cand.source)) {
                        epTitles = fetchBangumiEpisodeTitles(cand.subjectId);
                    } else if ("douban".equals(cand.source)) {
                        JSONObject detail = fetchDoubanDetail(cand.kind, cand.subjectId);
                        if (detail != null) {
                            String intro = detail.optString("intro", "").trim();
                            if (!intro.isEmpty()) synopsis = intro;
                            JSONObject pic = detail.optJSONObject("pic");
                            if (pic != null) {
                                String large = pic.optString("large", "").trim();
                                if (!large.isEmpty()) poster = large;
                            }
                            JSONObject rating = detail.optJSONObject("rating");
                            if (rating != null && rating.optDouble("value", 0) > 0) {
                                score = rating.optDouble("value", score);
                            }
                            int epCnt = detail.optInt("episodes_count", 0);
                            if (epCnt > 0) totalEps = epCnt;
                            String y = detail.optString("year", "").trim();
                            if (!y.isEmpty()) year = y;
                        }
                    }

                    if (!"tmdb".equals(cand.source)) {
                        if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                            TvTmdbArtworkClient.ArtworkResult tmdb =
                                    TvTmdbArtworkClient.resolveArtwork(
                                            a, cand.title, year, !"movie".equals(cand.kind));
                            if (tmdb != null) {
                                if (tmdb.tmdbId != null && !tmdb.tmdbId.isEmpty()) {
                                    resolvedTmdbId = tmdb.tmdbId;
                                    resolvedMediaType =
                                            tmdb.mediaType != null && !tmdb.mediaType.isEmpty()
                                                    ? tmdb.mediaType
                                                    : cand.kind;
                                }
                                if (tmdb.hasPoster()) poster = tmdb.posterUrl;
                                if (tmdb.hasBackdrop()) backdropUrl = tmdb.backdropUrl;
                                if (tmdb.hasLogo()) logoUrl = tmdb.logoUrl;
                            }
                        }
                        if (logoUrl.isEmpty()) {
                            String galleryUrl =
                                    TvClearLogoResolver.findPreferredGalleryLogo(
                                            cand.title, year, !"movie".equals(cand.kind));
                            if (galleryUrl != null && !galleryUrl.isEmpty()) logoUrl = galleryUrl;
                        }
                    }

                    record.scrapeDisabled = false;
                    record.logoDisabled = false;
                    record.manualLogoSelected = !logoUrl.isEmpty();
                    record.matchedTitle = cand.title;
                    record.metadataSource = cand.source;
                    record.subjectId = cand.subjectId;
                    record.tmdbId = resolvedTmdbId;
                    record.mediaType = resolvedMediaType;
                    record.posterUrl = poster == null ? "" : poster;
                    record.synopsis = synopsis == null ? "" : synopsis;
                    record.year = year == null ? "" : year;
                    record.doubanScore = score;
                    record.totalEpisodes = totalEps;
                    record.danmuTitleOverride = cand.title;
                    if (!epTitles.isEmpty()) {
                        record.officialEpisodeTitles.clear();
                        record.officialEpisodeTitles.putAll(epTitles);
                    }
                    record.backdropUrl = backdropUrl == null ? "" : backdropUrl;
                    record.logoUrl = logoUrl == null ? "" : logoUrl;
                    SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record);
                    if (!record.backdropUrl.isEmpty() || !record.logoUrl.isEmpty()) {
                        SeriesScrapeStore.saveArtworkOverride(
                                a,
                                siteKey,
                                videoId,
                                cand.title,
                                record.backdropUrl,
                                record.logoUrl);
                    }

                    final int hydratedCount = epTitles.size();
                    a.ui.post(
                            () -> {
                                if (a.isFinishing()) return;
                                applyOverrideToVideo(video, record);
                                String msg = "已绑定「" + cand.title + "」";
                                if (hydratedCount > 0) {
                                    msg += " · 已同步 " + hydratedCount + " 集官方标题";
                                }
                                a.toast(msg);
                                if (onUpdated != null) onUpdated.run();
                                if (openLogoPickerAfter) {
                                    showClearLogoPickerEntry(
                                            a, siteKey, videoId, rawTitle, video, record,
                                            onUpdated);
                                }
                            });
                });
    }

    static void applyOverrideToVideo(Cms.Video video, SeriesScrapeStore.OverrideRecord record) {
        if (video == null || record == null || record.scrapeDisabled) return;
        if (!record.posterUrl.isEmpty()) video.poster = record.posterUrl;
        if (!record.synopsis.isEmpty()) video.description = record.synopsis;
        if (!record.year.isEmpty()) video.year = record.year;
        if (record.doubanScore > 0.1) {
            video.doubanScore = String.format(Locale.US, "%.1f", record.doubanScore);
        }
    }

    // =========================================================================
    // Danmu Anime Binder
    // =========================================================================

    private static void showDanmuAnimeBinder(
            final MainActivity a,
            final String siteKey,
            final String videoId,
            final String rawTitle,
            final SeriesScrapeStore.OverrideRecord record,
            final Runnable onUpdated) {
        DanmuSettingsPanel.DanmuConfig cfg = DanmuSettingsPanel.loadConfig(a, a.isTvDevice());
        final DandanplayProvider provider = cfg.createProvider();
        if (provider.getConfiguredOrigins().isEmpty()) {
            a.toast("尚未配置弹幕服务源，请先在播放器的「弹幕设置」中填写弹幕服务器地址");
            return;
        }
        final String defaultQuery =
                !record.danmuTitleOverride.isEmpty()
                        ? record.danmuTitleOverride
                        : (!record.matchedTitle.isEmpty()
                                ? record.matchedTitle
                                : TvSeriesScraper.cleanWorkTitle(rawTitle));
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(defaultQuery);
        input.setSelection(defaultQuery.length());
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint("输入番剧 / 剧集名称搜索弹幕库");
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        LinearLayout box = a.vertical();
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        box.addView(
                TvQrInputHelper.wrap(a, input, "弹幕番剧名称"), new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("绑定精准弹幕番剧")
                .setMessage("绑定后，本剧所有剧集都将固定从所选番剧按刮削后的真实集号拉取弹幕。")
                .setView(box)
                .setPositiveButton(
                        "搜索弹幕库",
                        (d, w) -> {
                            final String q =
                                    input.getText().toString().trim().isEmpty()
                                            ? defaultQuery
                                            : input.getText().toString().trim();
                            a.toast("正在检索弹幕番剧「" + q + "」…");
                            a.worker.execute(
                                    () -> {
                                        try {
                                            DanmuProvider.CancellationToken token =
                                                    new DanmuProvider.CancellationToken();
                                            List<DanmuProvider.Candidate> found =
                                                    provider.matchOrSearch(
                                                            new DanmuProvider.MatchQuery(
                                                                    q, "", 0, 0L),
                                                            token);
                                            final Map<String, DanmuProvider.Candidate> uniqueAnime =
                                                    new LinkedHashMap<>();
                                            if (found != null) {
                                                for (DanmuProvider.Candidate c : found) {
                                                    if (c == null
                                                            || c.animeId == null
                                                            || c.animeId.isEmpty()) continue;
                                                    String k = c.sourceOrigin + "|" + c.animeId;
                                                    if (!uniqueAnime.containsKey(k)) {
                                                        uniqueAnime.put(k, c);
                                                    }
                                                }
                                            }
                                            final List<DanmuProvider.Candidate> animeList =
                                                    new ArrayList<>(uniqueAnime.values());
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing()) return;
                                                        if (animeList.isEmpty()) {
                                                            a.toast("弹幕库未找到匹配番剧，请更换关键词");
                                                            return;
                                                        }
                                                        String[] opts =
                                                                new String[animeList.size()];
                                                        for (int i = 0; i < animeList.size(); i++) {
                                                            DanmuProvider.Candidate c =
                                                                    animeList.get(i);
                                                            opts[i] =
                                                                    c.animeTitle
                                                                            + "  (ID: "
                                                                            + c.animeId
                                                                            + ")";
                                                        }
                                                        new AppDialog.Builder(a)
                                                                .setTitle("选择要绑定的弹幕番剧")
                                                                .setWide(true)
                                                                .setItems(
                                                                        opts,
                                                                        (dlg, idx) -> {
                                                                            DanmuProvider.Candidate
                                                                                    picked =
                                                                                            animeList
                                                                                                    .get(
                                                                                                            idx);
                                                                            record.danmuAnimeId =
                                                                                    picked.animeId;
                                                                            record.danmuTitleOverride =
                                                                                    picked.animeTitle;
                                                                            record.danmuOrigin =
                                                                                    picked.sourceOrigin;
                                                                            SeriesScrapeStore.save(
                                                                                    a, siteKey,
                                                                                    videoId,
                                                                                    rawTitle,
                                                                                    record);
                                                                            a.toast(
                                                                                    "已绑定弹幕番剧："
                                                                                            + picked.animeTitle);
                                                                            if (onUpdated != null)
                                                                                onUpdated.run();
                                                                        })
                                                                .setNegativeButton("取消", null)
                                                                .show();
                                                    });
                                        } catch (Exception e) {
                                            AppLog.w(
                                                    "TvSeriesScrapeDialog",
                                                    "Danmu search failed",
                                                    e);
                                            a.ui.post(() -> a.toast("弹幕番剧搜索失败，请检查弹幕服务地址"));
                                        }
                                    });
                        })
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    // =========================================================================
    // Metadata Search Backends (TMDB API + TMDB Public Web + Douban + Bangumi)
    // =========================================================================

    static List<MediaCandidate> searchTmdbAllModes(MainActivity a, String query) {
        List<MediaCandidate> out = new ArrayList<>();
        String clean = TvSeriesScraper.cleanWorkTitle(query);
        if (clean.isEmpty()) return out;
        if (a != null && TvTmdbArtworkClient.hasValidApiKey(a)) {
            for (TvTmdbArtworkClient.TmdbSearchCandidate c :
                    TvTmdbArtworkClient.searchMediaCandidates(a, clean)) {
                out.add(
                        new MediaCandidate(
                                "tmdb",
                                c.tmdbId,
                                c.mediaType,
                                c.title,
                                c.originalTitle,
                                c.year,
                                c.score,
                                0,
                                c.posterUrl,
                                c.backdropUrl,
                                c.overview));
            }
        }
        if (out.isEmpty()) {
            for (TvPublicLogoGallery.WebSearchHit hit :
                    TvPublicLogoGallery.searchPublicWorks(clean)) {
                out.add(
                        new MediaCandidate(
                                "tmdb",
                                hit.tmdbId,
                                hit.mediaType,
                                hit.title,
                                hit.originalTitle,
                                hit.year,
                                0.0,
                                0,
                                hit.posterUrl,
                                "",
                                hit.overview));
            }
        }
        return out;
    }

    static List<MediaCandidate> searchAllMetadataSources(
            MainActivity a, String query, Cms.Video video) {
        List<MediaCandidate> merged = new ArrayList<>();
        String clean = TvSeriesScraper.cleanWorkTitle(query);
        if (clean.isEmpty()) return merged;
        merged.addAll(searchTmdbAllModes(a, clean));
        merged.addAll(searchDouban(clean));
        merged.addAll(searchBangumi(clean));
        final String targetYear =
                !extractOptionalYear(query).isEmpty()
                        ? extractOptionalYear(query)
                        : (video != null && video.year != null
                                ? DoubanScoreRepository.extractYear(video.year)
                                : "");
        final boolean likelyTv = video != null && ImmersivePoster.likelySeries(video);
        if (merged.size() > 1) {
            Collections.sort(
                    merged,
                    (x, y) -> {
                        int sx =
                                TvSeriesScraper.scoreMetadataCandidate(
                                                query,
                                                targetYear,
                                                likelyTv,
                                                0,
                                                x.title,
                                                x.year,
                                                x.kind,
                                                x.totalEpisodes,
                                                x.posterUrl,
                                                x.score)
                                        + ("tmdb".equals(x.source) ? 12 : 0)
                                        + (isExactCandidateMatch(x, query, targetYear) ? 25 : 0);
                        int sy =
                                TvSeriesScraper.scoreMetadataCandidate(
                                                query,
                                                targetYear,
                                                likelyTv,
                                                0,
                                                y.title,
                                                y.year,
                                                y.kind,
                                                y.totalEpisodes,
                                                y.posterUrl,
                                                y.score)
                                        + ("tmdb".equals(y.source) ? 12 : 0)
                                        + (isExactCandidateMatch(y, query, targetYear) ? 25 : 0);
                        return Integer.compare(sy, sx);
                    });
        }
        return merged;
    }

    static List<MediaCandidate> searchDoubanAndBangumi(String query) {
        List<MediaCandidate> merged = new ArrayList<>();
        String clean = TvSeriesScraper.cleanWorkTitle(query);
        if (clean.isEmpty()) return merged;
        merged.addAll(searchDouban(clean));
        merged.addAll(searchBangumi(clean));
        final String targetYear = extractOptionalYear(query);
        if (merged.size() > 1) {
            java.util.Collections.sort(
                    merged,
                    (a, b) -> {
                        int sa =
                                TvSeriesScraper.scoreMetadataCandidate(
                                        query,
                                        targetYear,
                                        true,
                                        0,
                                        a.title,
                                        a.year,
                                        a.kind,
                                        a.totalEpisodes,
                                        a.posterUrl,
                                        a.score);
                        int sb =
                                TvSeriesScraper.scoreMetadataCandidate(
                                        query,
                                        targetYear,
                                        true,
                                        0,
                                        b.title,
                                        b.year,
                                        b.kind,
                                        b.totalEpisodes,
                                        b.posterUrl,
                                        b.score);
                        return Integer.compare(sb, sa);
                    });
        }
        return merged;
    }

    private static String extractOptionalYear(String raw) {
        if (raw == null) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(?<![0-9])(19[4-9]\\d|20[0-3]\\d)(?![0-9])")
                        .matcher(raw);
        String found = "";
        while (m.find()) {
            found = m.group(1);
        }
        return found;
    }

    private static List<MediaCandidate> searchDouban(String query) {
        List<MediaCandidate> out = new ArrayList<>();
        try {
            String url =
                    "https://m.douban.com/rexxar/api/v2/search/weixin?q="
                            + URLEncoder.encode(query, StandardCharsets.UTF_8.name())
                            + "&start=0&count=8";
            String body =
                    httpGet(
                            url,
                            "https://m.douban.com/",
                            "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36");
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            JSONObject subjects = root.optJSONObject("subjects");
            JSONArray items = subjects != null ? subjects.optJSONArray("items") : null;
            if (items == null) return out;
            for (int i = 0; i < items.length() && out.size() < 6; i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                JSONObject target = item.optJSONObject("target");
                if (target == null) continue;
                String id = target.optString("id", "").trim();
                String title = target.optString("title", "").trim();
                if (id.isEmpty() || title.isEmpty()) continue;
                String type = item.optString("target_type", "movie");
                String kind = "tv".equalsIgnoreCase(type) ? "tv" : "movie";
                String year = target.optString("year", "").trim();
                double score = 0.0;
                JSONObject rating = target.optJSONObject("rating");
                if (rating != null) score = rating.optDouble("value", 0.0);
                String poster = target.optString("cover_url", "").trim();
                out.add(new MediaCandidate("douban", id, kind, title, year, score, 0, poster, ""));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<MediaCandidate> searchBangumi(String query) {
        List<MediaCandidate> out = new ArrayList<>();
        try {
            String url =
                    "https://api.bgm.tv/search/subject/"
                            + URLEncoder.encode(query, StandardCharsets.UTF_8.name())
                            + "?responseGroup=large&max_results=6";
            String body = httpGet(url, null, "MarcoMovie/0.6.3 (AndroidTV)");
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            JSONArray list = root.optJSONArray("list");
            if (list == null) return out;
            for (int i = 0; i < list.length() && out.size() < 6; i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                int type = item.optInt("type", 0);
                if (type != 2 && type != 6) continue; // 2=anime, 6=real TV/drama
                String id = String.valueOf(item.optInt("id", 0));
                if ("0".equals(id)) continue;
                String nameCn = item.optString("name_cn", "").trim();
                String name = nameCn.isEmpty() ? item.optString("name", "").trim() : nameCn;
                if (name.isEmpty()) continue;
                String airDate = item.optString("air_date", "").trim();
                String year = airDate.length() >= 4 ? airDate.substring(0, 4) : "";
                double score = 0.0;
                JSONObject rating = item.optJSONObject("rating");
                if (rating != null) score = rating.optDouble("score", 0.0);
                int eps = item.optInt("eps_count", item.optInt("eps", 0));
                String poster = "";
                JSONObject images = item.optJSONObject("images");
                if (images != null) {
                    poster = images.optString("large", images.optString("common", "")).trim();
                }
                String summary = item.optString("summary", "").trim();
                out.add(
                        new MediaCandidate(
                                "bangumi", id, "tv", name, year, score, eps, poster, summary));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static JSONObject fetchDoubanDetail(String kind, String subjectId) {
        if (subjectId == null || subjectId.isEmpty()) return null;
        try {
            String url = "https://m.douban.com/rexxar/api/v2/" + kind + "/" + subjectId;
            String body =
                    httpGet(
                            url,
                            "https://m.douban.com/",
                            "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36");
            if (body != null && body.trim().startsWith("{")) {
                return new JSONObject(body);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static Map<Integer, String> fetchBangumiEpisodeTitles(String subjectId) {
        Map<Integer, String> map = new LinkedHashMap<>();
        if (subjectId == null || subjectId.isEmpty()) return map;
        try {
            String url =
                    "https://api.bgm.tv/v0/episodes?subject_id="
                            + URLEncoder.encode(subjectId, StandardCharsets.UTF_8.name())
                            + "&type=0&limit=100";
            String body = httpGet(url, null, "MarcoMovie/0.6.3 (AndroidTV)");
            if (body == null || body.isEmpty()) return map;
            JSONObject root = new JSONObject(body);
            JSONArray data = root.optJSONArray("data");
            if (data == null) return map;
            for (int i = 0; i < data.length(); i++) {
                JSONObject ep = data.optJSONObject(i);
                if (ep == null) continue;
                int epNum = (int) Math.round(ep.optDouble("ep", ep.optDouble("sort", 0)));
                if (epNum <= 0) continue;
                String nameCn = ep.optString("name_cn", "").trim();
                String name = nameCn.isEmpty() ? ep.optString("name", "").trim() : nameCn;
                if (!name.isEmpty()) {
                    map.put(epNum, name);
                }
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private static String httpGet(String url, String referer, String ua) throws IOException {
        Request.Builder rb = new Request.Builder().url(url).header("User-Agent", ua);
        if (referer != null && !referer.isEmpty()) {
            rb.header("Referer", referer);
        }
        try (Response resp = HTTP.newCall(rb.build()).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) return "";
            return resp.body().string();
        }
    }
}
